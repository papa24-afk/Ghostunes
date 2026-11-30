// The Spotify home page reader (electron/spotify-home-scrape.js) on Spotify-shaped markup.
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const { JSDOM } = require('jsdom');

const html = `<main>
<section aria-label="Popular radio"><div><h2><a href="/section/x">Popular radio</a></h2></div>
  <div data-encore-id="card" role="group">
    <a href="/playlist/37i9dQZF1E4Drake"><img src="https://i.scdn.co/drake.jpg"></a>
    <a href="/playlist/37i9dQZF1E4Drake" title="Drake Radio"><span data-encore-id="text">Drake Radio</span></a>
    <div><span data-encore-id="text">Drake, Kendrick Lamar, Chris Brown</span></div>
  </div>
  <div data-encore-id="card" role="group">
    <img src="https://i.scdn.co/sza.jpg"><a href="/playlist/37i9dQZF1E4SZA"><span>SZA Radio</span></a><div><span>Rihanna, Travis Scott</span></div>
  </div>
</section>
<section><h2>Popular artists</h2><div role="group"><a href="/artist/1"><span>Rema</span></a></div></section>
<section><h2>Made for you</h2><div role="group"><a href="/playlist/37i9dQZF1MixA?si=1"><span>Daily Mix 1</span></a></div></section>
</main>`;
const dom = new JSDOM(html, { runScripts: 'outside-only' });
const out = JSON.parse(dom.window.eval(fs.readFileSync(path.join(__dirname, '..', 'electron', 'spotify-home-scrape.js'), 'utf8')));
assert.deepEqual(out, [
  { title: 'Popular radio', items: [
    { id: '37i9dQZF1E4Drake', title: 'Drake Radio', subtitle: 'Drake, Kendrick Lamar, Chris Brown', thumbnail: 'https://i.scdn.co/drake.jpg' },
    { id: '37i9dQZF1E4SZA', title: 'SZA Radio', subtitle: 'Rihanna, Travis Scott', thumbnail: 'https://i.scdn.co/sza.jpg' },
  ] },
  { title: 'Made for you', items: [{ id: '37i9dQZF1MixA', title: 'Daily Mix 1', subtitle: '', thumbnail: '' }] },
]);
assert.equal(fs.readFileSync(path.join(__dirname, '..', 'electron', 'spotify-home-scrape.js'), 'utf8'),
  fs.readFileSync(path.join(__dirname, '..', 'mobile-android', 'app', 'src', 'main', 'assets', 'spotify-home-scrape.js'), 'utf8'), 'phone copy matches');
console.log('PASS: Spotify home page shelves are read (titles, playlist cards, artists skipped)');
