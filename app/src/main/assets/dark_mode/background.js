let port = null;
let enabled = true;

function broadcast() {
  browser.tabs.query({}).then((tabs) => {
    for (const tab of tabs) {
      if (tab.id != null) {
        browser.tabs.sendMessage(tab.id, { type: "DARK_MODE", enabled }).catch(() => {});
      }
    }
  }).catch(() => {});
}

function connectNative() {
  try {
    port = browser.runtime.connectNative("lite_dark_mode");
    port.onMessage.addListener((msg) => {
      if (msg && typeof msg.enabled === "boolean") {
        enabled = msg.enabled;
        broadcast();
      }
    });
    port.onDisconnect.addListener(() => {
      port = null;
      setTimeout(connectNative, 1500);
    });
  } catch (_) {
    setTimeout(connectNative, 2000);
  }
}

browser.runtime.onMessage.addListener((msg, sender) => {
  if (msg && msg.type === "GET_DARK_MODE") {
    return Promise.resolve({ enabled });
  }
});

connectNative();
