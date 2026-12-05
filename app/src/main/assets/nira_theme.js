// Applies the app's Material 3 palette (passed as query params) to the error page.
(function () {
    var q = new URLSearchParams(document.documentURI.split('?').slice(1).join('?'));
    var map = {
        nbg: '--bg', nfg: '--fg', nfv: '--fg-variant', npr: '--primary', nop: '--on-primary',
        npc: '--primary-container', nopc: '--on-primary-container',
        nsc: '--secondary-container', nosc: '--on-secondary-container',
        ntc: '--tertiary-container', notc: '--on-tertiary-container',
        nsh: '--surface-high', nol: '--outline'
    };
    var root = document.documentElement;
    Object.keys(map).forEach(function (k) {
        var v = q.get(k);
        if (v && /^[0-9A-Fa-f]{6}$/.test(v)) root.style.setProperty(map[k], '#' + v);
    });
    if (q.has('nd')) root.style.colorScheme = q.get('nd') === '1' ? 'dark' : 'light';
})();
