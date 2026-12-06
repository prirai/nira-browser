(function () {
  "use strict";

  browser.runtime.onMessage.addListener(function (msg) {
    if (!msg || msg.type !== "nira:dlname") return;
    // GeckoView rejects a native message that gets no reply.
    return browser.runtime.sendNativeMessage("nira.dlnames", { type: "name", url: msg.url, name: msg.name })
      .then(function () { return true; }, function () { return false; });
  });
})();
