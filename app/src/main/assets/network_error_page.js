(function () {
    var params = new URLSearchParams(document.documentURI.split('?').slice(1).join('?'));
    var $ = function (id) { return document.getElementById(id); };

    document.title = params.get('title') || '';
    $('title').innerHTML = params.get('title') || '';
    $('description').innerHTML = params.get('description') || '';
    $('tryAgain').innerHTML = params.get('button') || 'Try again';

    // Reload automatically when the network returns.
    window.addEventListener('online', function () {
        setTimeout(function () { window.location.reload(); }, 900);
    });

    $('tryAgain').addEventListener('click', function () { window.location.reload(); });
    // The interceptor catches this address and opens the native game.
    $('playBtn').addEventListener('click', function () { window.location.href = 'http://2048.nira.invalid/'; });
})();
