// Loads the web page's mobile gate (wasmJsMain/resources/mobile-gate.js) into the karma page, so
// MobileGateTest drives the real script rather than a copy of its rules. It only defines
// `window.chessMobileGate`; index.html is what acts on it.
config.files.push({
    pattern: __dirname + '/kotlin/mobile-gate.js',
    included: true,
    served: true,
    watched: false
});
