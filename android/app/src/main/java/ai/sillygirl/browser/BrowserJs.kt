package ai.sillygirl.browser

import org.json.JSONObject

/**
 * JavaScript snippets injected into the built-in WebView.
 *
 * Every script is a self-executing function returning a JSON string. The
 * wrappers catch exceptions because `WebView.evaluateJavascript` otherwise
 * hands the caller a bare `null` with no explanation.
 */
object BrowserJs {

    private fun quote(value: String): String = JSONObject.quote(value)

    private fun guarded(body: String): String = """
        (function() {
            try {
                $body
            } catch (e) {
                return JSON.stringify({error: 'Script threw: ' + ((e && e.name) || 'Error') + ': ' + ((e && e.message) || String(e))});
            }
        })()
    """.trimIndent()

    fun click(selector: String): String = guarded(
        """
        var el = document.querySelector(${quote(selector)});
        if (!el) return JSON.stringify({error: 'Element not found: ' + ${quote(selector)}});
        if (el.disabled) return JSON.stringify({error: 'Element is disabled', tag: el.tagName});
        var link = el.closest ? el.closest('a') : null;
        if (link && link.target === '_blank') link.target = '_self';
        try { el.scrollIntoView({block: 'center', inline: 'center'}); } catch (e) {}
        try { el.focus(); } catch (e) {}
        var opts = {bubbles: true, cancelable: true, view: window};
        el.dispatchEvent(new MouseEvent('mouseover', opts));
        el.dispatchEvent(new MouseEvent('mousemove', opts));
        el.dispatchEvent(new MouseEvent('mousedown', opts));
        el.dispatchEvent(new MouseEvent('mouseup', opts));
        el.click();
        var label = (el.innerText || el.value || el.getAttribute('aria-label') || el.title || '') + '';
        return JSON.stringify({clicked: true, tag: el.tagName, text: label.substring(0, 120)});
        """
    )

    fun clickAt(x: Int, y: Int): String = guarded(
        """
        var el = document.elementFromPoint($x, $y);
        if (!el) return JSON.stringify({error: 'No element at ($x, $y)'});
        if (el.disabled) return JSON.stringify({error: 'Element is disabled', tag: el.tagName});
        var link = el.closest ? el.closest('a') : null;
        if (link && link.target === '_blank') link.target = '_self';
        try { el.focus(); } catch (e) {}
        var opts = {bubbles: true, cancelable: true, view: window, clientX: $x, clientY: $y};
        el.dispatchEvent(new MouseEvent('mouseover', opts));
        el.dispatchEvent(new MouseEvent('mousemove', opts));
        el.dispatchEvent(new MouseEvent('mousedown', opts));
        el.dispatchEvent(new MouseEvent('mouseup', opts));
        el.click();
        var label = (el.innerText || el.value || el.getAttribute('aria-label') || el.title || '') + '';
        return JSON.stringify({clicked: true, tag: el.tagName, text: label.substring(0, 120), x: $x, y: $y});
        """
    )

    fun type(selector: String?, text: String): String = guarded(
        """
        var el = ${if (selector.isNullOrBlank()) "document.activeElement" else "document.querySelector(${quote(selector)})"};
        if (!el) return JSON.stringify({error: 'Element not found' + (${quote(selector ?: "")} ? ': ' + ${quote(selector ?: "")} : '')});
        try { el.scrollIntoView({block: 'center', inline: 'center'}); } catch (e) {}
        try { el.focus(); } catch (e) {}
        var value = ${quote(text)};
        if (el.isContentEditable) {
            try {
                document.execCommand('selectAll', false, null);
                document.execCommand('insertText', false, value);
            } catch (e) {
                el.textContent = value;
            }
        } else if (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') {
            var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
            var desc = Object.getOwnPropertyDescriptor(proto, 'value');
            if (desc && desc.set) { desc.set.call(el, value); } else { el.value = value; }
        } else {
            el.value = value;
        }
        el.dispatchEvent(new Event('input', {bubbles: true}));
        el.dispatchEvent(new Event('change', {bubbles: true}));
        return JSON.stringify({typed: true, tag: el.tagName, length: value.length});
        """
    )

    fun pressEnter(): String = guarded(
        """
        var el = document.activeElement;
        var opts = {bubbles: true, cancelable: true, key: 'Enter', code: 'Enter', keyCode: 13, which: 13};
        var prevented = false;
        if (el) {
            prevented = el.dispatchEvent(new KeyboardEvent('keydown', opts)) === false;
            el.dispatchEvent(new KeyboardEvent('keypress', opts));
            el.dispatchEvent(new KeyboardEvent('keyup', opts));
        }
        if (!prevented && el && el.form && typeof el.form.requestSubmit === 'function') {
            try {
                el.form.requestSubmit();
                return JSON.stringify({pressed: 'Enter', submitted: true});
            } catch (e) {}
        }
        return JSON.stringify({pressed: 'Enter', submitted: false});
        """
    )

    fun getText(selector: String?): String = guarded(
        """
        var el = ${if (selector.isNullOrBlank()) "document.body" else "document.querySelector(${quote(selector)})"};
        if (!el) return JSON.stringify({error: 'Element not found: ' + ${quote(selector ?: "")}});
        var text = (el.innerText || el.textContent || '');
        text = text.replace(/\n{3,}/g, '\n\n').trim();
        return JSON.stringify({
            text: text.substring(0, 20000),
            length: text.length,
            url: location.href,
            title: document.title
        });
        """
    )

    fun getReadable(): String = guarded(
        """
        var selectors = ['article', 'main', '[role="main"]', '.article-body',
            '.post-content', '.entry-content', '#content', '.content'];
        var best = null;
        var bestScore = 0;
        for (var i = 0; i < selectors.length; i++) {
            var candidate = document.querySelector(selectors[i]);
            if (!candidate) continue;
            var style = window.getComputedStyle(candidate);
            if (style && (style.display === 'none' || style.visibility === 'hidden')) continue;
            var score = ((candidate.innerText || candidate.textContent || '') + '').length;
            if (score > bestScore) { best = candidate; bestScore = score; }
        }
        if (!best) best = document.body;
        if (!best) return JSON.stringify({error: 'The page has no readable body yet'});
        var text = (best.innerText || best.textContent || '');
        text = text.replace(/\n{3,}/g, '\n\n').trim();
        return JSON.stringify({
            text: text.substring(0, 20000),
            length: text.length,
            url: location.href,
            title: document.title
        });
        """
    )

    fun scroll(direction: String, amount: Int, selector: String?): String = guarded(
        """
        var delta = ${if (direction.equals("up", ignoreCase = true)) "-$amount" else amount};
        var target = ${if (selector.isNullOrBlank()) "null" else "document.querySelector(${quote(selector)})"};
        if (${if (selector.isNullOrBlank()) "false" else "!target"}) {
            return JSON.stringify({error: 'Scroll container not found: ' + ${quote(selector ?: "")}});
        }
        if (target) {
            target.scrollBy(0, delta);
        } else {
            window.scrollBy(0, delta);
        }
        var doc = document.documentElement;
        return JSON.stringify({
            scrolled: delta,
            scrollX: Math.round(window.scrollX || 0),
            scrollY: Math.round(window.scrollY || 0),
            pageHeight: doc ? doc.scrollHeight : 0,
            viewportHeight: window.innerHeight || 0
        });
        """
    )

    fun pageInfo(): String = guarded(
        """
        var doc = document.documentElement;
        return JSON.stringify({
            url: location.href,
            title: document.title,
            readyState: document.readyState,
            viewportWidth: window.innerWidth || 0,
            viewportHeight: window.innerHeight || 0,
            pageWidth: doc ? doc.scrollWidth : 0,
            pageHeight: doc ? doc.scrollHeight : 0,
            scrollX: Math.round(window.scrollX || 0),
            scrollY: Math.round(window.scrollY || 0)
        });
        """
    )

    fun executeJs(script: String): String = """
        (async function() {
            try {
                var __result = await (async function() {
                    $script
                })();
                if (typeof __result === 'string') return JSON.stringify({result: __result});
                if (__result === undefined) return JSON.stringify({result: 'undefined'});
                try {
                    return JSON.stringify({result: JSON.stringify(__result)});
                } catch (e) {
                    return JSON.stringify({result: String(__result)});
                }
            } catch (e) {
                return JSON.stringify({error: 'Script threw: ' + ((e && e.name) || 'Error') + ': ' + ((e && e.message) || String(e))});
            }
        })()
    """.trimIndent()

    fun findElements(selector: String?): String = guarded(
        """
        var query = ${quote(selector ?: "a,button,input,textarea,select,[role=button],[role=link],[onclick],[contenteditable=true]")};
        var nodes = Array.prototype.slice.call(document.querySelectorAll(query)).slice(0, 120);
        function cssPath(el) {
            if (el.id) {
                try { return '#' + CSS.escape(el.id); } catch (e) { return '#' + el.id; }
            }
            var parts = [];
            var cur = el;
            while (cur && cur.nodeType === 1 && cur !== document.documentElement && parts.length < 5) {
                var part = cur.tagName.toLowerCase();
                if (cur.className && typeof cur.className === 'string') {
                    var classes = cur.className.trim().split(/\s+/).filter(Boolean).slice(0, 2);
                    for (var i = 0; i < classes.length; i++) {
                        try { part += '.' + CSS.escape(classes[i]); } catch (e) { part += '.' + classes[i]; }
                    }
                }
                var parent = cur.parentElement;
                if (parent) {
                    var sameTag = Array.prototype.filter.call(parent.children, function(c) {
                        return c.tagName === cur.tagName;
                    });
                    if (sameTag.length > 1) part += ':nth-of-type(' + (sameTag.indexOf(cur) + 1) + ')';
                }
                parts.unshift(part);
                cur = parent;
            }
            return parts.join(' > ');
        }
        var out = [];
        for (var i = 0; i < nodes.length && out.length < 60; i++) {
            var el = nodes[i];
            var rect = el.getBoundingClientRect();
            if (rect.width <= 0 || rect.height <= 0) continue;
            var style = window.getComputedStyle(el);
            if (style && (style.display === 'none' || style.visibility === 'hidden')) continue;
            var label = (el.innerText || el.value || el.getAttribute('aria-label') ||
                el.placeholder || el.title || el.name || '') + '';
            out.push({
                tag: el.tagName.toLowerCase(),
                text: label.trim().replace(/\s+/g, ' ').substring(0, 120),
                selector: cssPath(el),
                type: el.type || '',
                href: el.href || '',
                x: Math.round(rect.left),
                y: Math.round(rect.top),
                width: Math.round(rect.width),
                height: Math.round(rect.height)
            });
        }
        return JSON.stringify({count: out.length, elements: out});
        """
    )

    fun hover(selector: String): String = guarded(
        """
        var el = document.querySelector(${quote(selector)});
        if (!el) return JSON.stringify({error: 'Element not found: ' + ${quote(selector)}});
        try { el.scrollIntoView({block: 'center', inline: 'center'}); } catch (e) {}
        var rect = el.getBoundingClientRect();
        var opts = {bubbles: true, cancelable: true, view: window,
            clientX: rect.left + rect.width / 2, clientY: rect.top + rect.height / 2};
        el.dispatchEvent(new MouseEvent('mouseover', opts));
        el.dispatchEvent(new MouseEvent('mouseenter', {bubbles: false, cancelable: true, view: window}));
        el.dispatchEvent(new MouseEvent('mousemove', opts));
        return JSON.stringify({hovered: true, tag: el.tagName});
        """
    )

    fun waitForDomStable(timeoutMs: Int): String = """
        (async function() {
            try {
                var started = Date.now();
                var lastMarker = null;
                var stable = 0;
                while (Date.now() - started < $timeoutMs) {
                    var body = document.body;
                    var marker = body
                        ? ((body.innerText || '').length + ':' + document.querySelectorAll('*').length)
                        : 'no-body';
                    if (marker === lastMarker) {
                        stable++;
                        if (stable >= 3) {
                            return JSON.stringify({stable: true, waitedMs: Date.now() - started});
                        }
                    } else {
                        stable = 0;
                        lastMarker = marker;
                    }
                    await new Promise(function(resolve) { setTimeout(resolve, 300); });
                }
                return JSON.stringify({stable: false, timedOut: true, waitedMs: Date.now() - started});
            } catch (e) {
                return JSON.stringify({error: 'Script threw: ' + ((e && e.name) || 'Error') + ': ' + ((e && e.message) || String(e))});
            }
        })()
    """.trimIndent()

    fun scrollPosition(): String = guarded(
        """
        var doc = document.documentElement;
        return JSON.stringify({
            x: Math.round(window.scrollX || 0),
            y: Math.round(window.scrollY || 0),
            pageHeight: doc ? doc.scrollHeight : 0,
            viewportHeight: window.innerHeight || 0
        });
        """
    )

    fun scrollTo(x: Int, y: Int): String =
        "(function(){ window.scrollTo($x, $y); return 'ok'; })()"

    fun documentHeightCss(): String =
        "(function(){ var d = document.documentElement; return (d && d.scrollHeight) || 0; })()"
}
