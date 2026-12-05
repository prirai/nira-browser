(function () {
  "use strict";
  var MAX = 60000;
  var lastLen = -1;

  function extract() {
    if (!document.body || (document.contentType || "").indexOf("html") < 0) return;
    var root = document.querySelector("article, main, [role=main]");
    var text = (root && root.innerText && root.innerText.length > 400 ? root : document.body).innerText || "";
    text = text.replace(/\n{3,}/g, "\n\n").trim().slice(0, MAX);
    if (text.length === lastLen) return;
    lastLen = text.length;
    browser.runtime.sendMessage({
      type: "nira:page",
      url: location.href,
      title: document.title || "",
      text: text,
    }).catch(function () {});
  }

  extract();
  // Many pages render after idle; refresh once they have settled.
  setTimeout(extract, 2500);
  setTimeout(extract, 8000);
})();
