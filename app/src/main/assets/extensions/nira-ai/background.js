(function () {
  "use strict";
  var MAX_PAGES = 16;
  var pages = new Map();
  var port = null;

  function strip(url) {
    return String(url || "").split("#")[0];
  }

  browser.runtime.onMessage.addListener(function (msg, sender) {
    if (!msg || msg.type !== "nira:page") return;
    var key = strip(msg.url);
    pages.delete(key);
    pages.set(key, { title: msg.title, text: msg.text, url: msg.url });
    while (pages.size > MAX_PAGES) pages.delete(pages.keys().next().value);
  });

  try {
    port = browser.runtime.connectNative("nira.ai.page");
    port.onMessage.addListener(function (msg) {
      if (!msg || msg.type !== "get") return;
      var page = pages.get(strip(msg.url)) || null;
      port.postMessage({
        type: "page",
        id: msg.id,
        title: page ? page.title : null,
        text: page ? page.text : null,
      });
    });
  } catch (e) { /* ignore */ }
})();
