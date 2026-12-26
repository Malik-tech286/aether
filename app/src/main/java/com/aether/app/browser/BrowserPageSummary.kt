package com.aether.app.browser

/**
 * The agent's cheap read of a page.
 *
 * Reading a page used to mean either the full DOM index (every control with an
 * id, which is long) or hand-written `browser_eval` for each site. Neither is
 * affordable on a page the agent is still learning: a router's own UI keeps its
 * state in form fields and selected options, and the only way to see them was to
 * guess the right query.
 *
 * This script returns one short, stable report instead: the forms, inputs,
 * selects, buttons and links the page actually shows, with their names, current
 * values and state, read across the page and every same-origin frame. Passwords
 * are never included. Nothing is clicked, typed or changed.
 */
internal object BrowserPageSummary {

    private const val MAX_INPUTS = 60
    private const val MAX_SELECTS = 25
    private const val MAX_BUTTONS = 30
    private const val MAX_LINKS = 60
    private const val MAX_TEXT = 1_200

    val SCRIPT: String = """
        (function(){
          try {
            const docs = [];
            const walk = function(win, depth){
              try {
                if (!win.document || depth > 4) return;
                docs.push({ doc: win.document, depth: depth, url: String((win.location && win.location.href) || '') });
                const frames = win.frames || [];
                for (let i = 0; i < frames.length; i++) {
                  try { walk(frames[i], depth + 1); } catch (e) {}
                }
              } catch (e) {}
            };
            walk(window, 0);

            const clean = function(value, limit){
              return String(value == null ? '' : value).replace(/\s+/g, ' ').trim().slice(0, limit);
            };
            const visible = function(el){
              try {
                const rect = el.getBoundingClientRect();
                const view = el.ownerDocument.defaultView;
                const style = view.getComputedStyle(el);
                return style.display !== 'none' && style.visibility !== 'hidden' &&
                  (rect.width > 0 || rect.height > 0);
              } catch (e) { return false; }
            };
            const where = function(entry){
              return entry.depth === 0 ? '[top]' : '[frame ' + entry.depth + ']';
            };

            const lines = [];
            const forms = [], inputs = [], selects = [], buttons = [], links = [];
            const seenLinks = {};

            for (const entry of docs) {
              const doc = entry.doc;
              for (const el of doc.querySelectorAll('form')) {
                if (forms.length >= 10) break;
                forms.push(where(entry) + ' action=' + (clean(el.getAttribute('action'), 100) || '(none)') +
                  ' method=' + (clean(el.getAttribute('method'), 10) || 'get') +
                  ' fields=' + el.querySelectorAll('input,select,textarea').length);
              }
              for (const el of doc.querySelectorAll('input,textarea')) {
                if (inputs.length >= ${MAX_INPUTS}) break;
                const tag = el.tagName.toLowerCase();
                const type = (clean(el.getAttribute('type'), 20) || (tag === 'textarea' ? 'textarea' : 'text')).toLowerCase();
                let line = where(entry) + ' ' + type;
                const name = clean(el.getAttribute('name'), 40);
                const id = clean(el.getAttribute('id'), 40);
                const label = clean(el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.getAttribute('title'), 60);
                if (name) line += ' name=' + name;
                if (id) line += ' id=' + id;
                if (label) line += ' label="' + label + '"';
                if (type === 'password') {
                  line += ' value=(hidden)';
                } else if (type !== 'checkbox' && type !== 'radio') {
                  const value = clean(el.value, 60);
                  line += ' value="' + value + '"';
                }
                if (type === 'checkbox' || type === 'radio') line += ' checked=' + (el.checked ? 'true' : 'false');
                if (el.disabled) line += ' disabled=true';
                if (!visible(el)) line += ' hidden=true';
                inputs.push(line);
              }
              for (const el of doc.querySelectorAll('select')) {
                if (selects.length >= ${MAX_SELECTS}) break;
                const name = clean(el.getAttribute('name'), 40);
                const id = clean(el.getAttribute('id'), 40);
                const opts = [];
                const options = el.options || [];
                for (let i = 0; i < options.length && i < 40; i++) {
                  const text = clean(options[i].text, 40);
                  opts.push(text + (options[i].selected ? ' (selected)' : ''));
                }
                let line = where(entry) + ' select';
                if (name) line += ' name=' + name;
                if (id) line += ' id=' + id;
                line += ' value="' + clean(el.value, 40) + '"';
                if (el.disabled) line += ' disabled=true';
                if (opts.length) line += ' options: ' + opts.join(' | ');
                selects.push(line);
              }
              for (const el of doc.querySelectorAll('button,input[type=submit],input[type=button],[role=button]')) {
                if (buttons.length >= ${MAX_BUTTONS}) break;
                const text = clean(el.innerText || el.value || el.getAttribute('aria-label'), 60);
                if (!text) continue;
                let line = where(entry) + ' "' + text + '"';
                const type = clean(el.getAttribute('type'), 20);
                if (type) line += ' type=' + type;
                if (el.disabled) line += ' disabled=true';
                buttons.push(line);
              }
              for (const el of doc.querySelectorAll('a[href]')) {
                if (links.length >= ${MAX_LINKS}) break;
                const href = clean(el.href, 160);
                if (!href || href.indexOf('javascript:') === 0) continue;
                const text = clean(el.innerText || el.getAttribute('title') || el.getAttribute('aria-label'), 60);
                const key = href + '|' + text;
                if (seenLinks[key]) continue;
                seenLinks[key] = true;
                links.push(where(entry) + (text ? ' "' + text + '"' : '') + ' -> ' + href);
              }
            }

            lines.push('Page: ' + (clean(document.title, 120) || '(no title)'));
            lines.push('URL: ' + String(location.href || ''));
            if (location.hash) lines.push('Hash route: ' + String(location.hash));
            lines.push('Frames read: ' + Math.max(0, docs.length - 1));
            const section = function(title, items){
              if (!items.length) return;
              lines.push('');
              lines.push(title + ' (' + items.length + '):');
              for (const item of items) lines.push('  ' + item);
            };
            section('Forms', forms);
            section('Inputs', inputs);
            section('Selects', selects);
            section('Buttons', buttons);
            section('Links', links);
            const body = clean(document.body ? document.body.innerText : '', ${MAX_TEXT});
            if (body) {
              lines.push('');
              lines.push('Visible text:');
              lines.push(body);
            }
            if (!forms.length && !inputs.length && !selects.length && !buttons.length && !links.length) {
              lines.push('');
              lines.push('(no controls or links found: the page may still be loading, or its UI lives inside a shadow root)');
            }
            return lines.join('\n');
          } catch (e) {
            return 'Could not read the page: ' + String((e && e.message) || e);
          }
        })()
    """.trimIndent()
}
