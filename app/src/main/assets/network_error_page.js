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

    var openGame = function () {
        $('gameCard').hidden = false;
        $('playBtn').hidden = true;
        $('gameCard').scrollIntoView({ behavior: 'smooth', block: 'center' });
    };
    $('playBtn').addEventListener('click', openGame);

    // Opened on purpose from the browser menu: no error, just the game.
    if (params.get('play') === '1') {
        document.title = '2048';
        $('title').textContent = '2048';
        $('description').hidden = true;
        $('tryAgain').hidden = true;
        $('playBtn').hidden = true;
        openGame();
    }
})();
