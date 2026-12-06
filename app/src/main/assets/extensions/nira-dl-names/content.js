(function () {
  "use strict";

  function report(href, name) {
    if (!href || !name) return;
    try {
      browser.runtime.sendMessage({ type: "nira:dlname", url: String(href), name: String(name) }).catch(function () {});
    } catch (e) { /* ignore */ }
  }

  // Anchors that are clicked while detached never reach a document listener, so the
  // page-world click() is wrapped as well and relayed through window.postMessage.
  function pagePatch() {
    try {
      var orig = HTMLAnchorElement.prototype.click;
      HTMLAnchorElement.prototype.click = function () {
        try {
          if (this.hasAttribute("download") && this.href) {
            window.postMessage({ __niraDl: true, href: this.href, name: this.getAttribute("download") }, "*");
          }
        } catch (e) { /* ignore */ }
        return orig.apply(this, arguments);
      };
    } catch (e) { /* ignore */ }
  }

  try {
    var script = document.createElement("script");
    script.textContent = "(" + pagePatch.toString() + ")();";
    (document.documentElement || document.head).appendChild(script);
    script.remove();
  } catch (e) { /* ignore */ }

  window.addEventListener("message", function (ev) {
    var d = ev.data;
    if (ev.source === window && d && d.__niraDl === true) report(d.href, d.name);
  });

  document.addEventListener("click", function (ev) {
    var el = ev.target;
    while (el && el.nodeType === 1 && el.tagName !== "A") el = el.parentElement;
    if (el && el.hasAttribute && el.hasAttribute("download")) report(el.href, el.getAttribute("download"));
  }, true);
})();
