// Gives the karma browser software WebGL (SwiftShader), so WebGlContextLossTest can lose real
// contexts with WEBGL_lose_context, Compose's own canvas included.
//
// Plain ChromeHeadless has had no WebGL at all since Chrome stopped falling back to SwiftShader on
// its own: getContext('webgl2') returns null, and ComposeViewport shows its "requires WebGL2" text
// instead of a canvas. These are the flags threejs-renderer's browser smoke test launches Chrome
// with (test/browser/run-browser-smoke.mjs). KGP's useKarma DSL cannot pass Chrome flags, so the
// launcher is replaced here. Software WebGL still cannot bring Filament up (Engine.create crashes);
// FrameLoopGateTest never calls init() for that reason.
config.set({
    browsers: ['ChromeHeadlessSwiftShader'],
    customLaunchers: {
        ChromeHeadlessSwiftShader: {
            base: 'ChromeHeadless',
            flags: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'],
        },
    },
});
