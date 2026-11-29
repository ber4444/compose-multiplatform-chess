// Phones and tablets get links to the mobile apps instead of the chess board; index.html asks this
// script before it fetches app.js, so a phone never downloads the ~12 MB of wasm behind the board.
//
// The karma test page loads this file too (karma.config.d/mobile-gate.js, pinned by MobileGateTest),
// so it must do nothing at load beyond defining `window.chessMobileGate`: index.html acts on it.
(function () {
    'use strict';

    function isMobileBrowser(nav) {
        // Chromium's own answer. It is false on Android tablets, so it can only ever say yes.
        if (nav.userAgentData && nav.userAgentData.mobile === true) return true;

        var ua = nav.userAgent || '';
        // "Mobile" is in every iOS browser's and Firefox for Android's user agent; "Android" without
        // it is an Android tablet, which has the Play Store too.
        if (/Android|iPhone|iPad|iPod|Mobile/.test(ua)) return true;

        // iPadOS Safari asks for desktop sites by default and reports itself as a Mac, as does an
        // iPhone's "Request Desktop Website". No Mac has a touchscreen.
        return /Macintosh/.test(ua) && nav.maxTouchPoints > 1;
    }

    window.chessMobileGate = { isMobileBrowser: isMobileBrowser };
})();
