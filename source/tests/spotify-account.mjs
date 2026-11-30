// Spotify track objects -> match sources (serverSpotifyAccount.js).
import assert from 'assert';
import { spotifySource } from '../serverSpotifyAccount.js';

const s = spotifySource({ type: 'track', id: 'x1', name: 'Essence', duration_ms: 248000, artists: [{ name: 'Wizkid' }, { name: 'Tems' }], album: { name: 'Made in Lagos', images: [{ url: 'big' }] } }, 3);
assert.deepEqual([s.title, s.artist, s.album, s.durationSeconds, s.duration, s.thumbnail, s.order, s.sourcePlatform], ['Essence', 'Wizkid, Tems', 'Made in Lagos', 248, '4:08', 'big', 3, 'spotify']);
assert.equal(spotifySource({ type: 'episode', name: 'Podcast' }, 1), null);
assert.equal(spotifySource({ type: 'track', name: 'My file', is_local: true }, 1), null);
assert.equal(spotifySource(null, 1), null);
console.log('PASS: Spotify account tracks become match sources (episodes / local files skipped)');

// Web player (pathfinder) answers -> profile, playlists, songs (spotifyPathfinder.js).
import * as pf from '../spotifyPathfinder.js';
import { acceptTemplates } from '../serverSpotifyAccount.js';

assert.deepEqual(pf.profile({ data: { me: { profile: { avatar: { sources: [{ url: 'https://i.scdn.co/a.jpg' }] }, name: 'Papa', username: 'p' } } } }), { name: 'Papa', photo: 'https://i.scdn.co/a.jpg' });

const lib = { data: { me: { libraryV3: { totalCount: 4, items: [
  { item: { _uri: 'spotify:collection:tracks', data: { __typename: 'PseudoPlaylist', name: 'Liked Songs' } } },
  { item: { data: { __typename: 'Playlist', uri: 'spotify:playlist:abc', name: 'Gym', images: { items: [{ sources: [{ url: 'https://mosaic.scdn.co/x' }] }] }, ownerV2: { data: { name: 'Papa', avatar: null } } } } },
  { item: { data: { __typename: 'Folder', name: 'Vibes', items: [{ item: { data: { uri: 'spotify:playlist:def', name: 'Afro' } } }] } } },
  { item: { data: { __typename: 'Artist', uri: 'spotify:artist:zz', profile: { name: 'Rema' } } } },
] } } } };
const pls = pf.playlists(lib);
assert.deepEqual(pls.map(p => [p.id, p.title]), [['abc', 'Gym'], ['def', 'Afro']]);
assert.equal(pls[0].thumbnail, 'https://mosaic.scdn.co/x');
assert.equal(pls[0].subtitle, 'Playlist · Papa');
assert.equal(pf.total(lib), 4);

const pl = { data: { playlistV2: { content: { totalCount: 3, items: [
  { itemV2: { data: { __typename: 'Track', uri: 'spotify:track:1', name: 'Essence', trackDuration: { totalMilliseconds: 248000 },
    artists: { items: [{ profile: { name: 'Wizkid' } }, { profile: { name: 'Tems' } }] }, albumOfTrack: { name: 'Made in Lagos', coverArt: { sources: [{ url: 'https://i.scdn.co/c' }] } } } } },
  { itemV2: { data: { __typename: 'RestrictedContent' } } },
  { itemV2: { data: { __typename: 'Episode', uri: 'spotify:episode:9', name: 'Podcast' } } },
] } } } };
const tr = pf.tracks(pl);
assert.deepEqual(tr.map(t => [t.title, t.artist, t.durationSeconds, t.album, t.thumbnail, t.sourceId]), [['Essence', 'Wizkid, Tems', 248, 'Made in Lagos', 'https://i.scdn.co/c', '1']]);
const liked = { data: { me: { library: { tracks: { totalCount: 1, items: [{ track: { _uri: 'spotify:track:2', data: { __typename: 'Track', name: 'Calm Down', duration: { totalMilliseconds: 239000 }, artists: { items: [{ profile: { name: 'Rema' } }] } } } }] } } } } };
assert.deepEqual(pf.tracks(liked).map(t => [t.title, t.artist, t.durationSeconds]), [['Calm Down', 'Rema', 239]]);
assert.equal(pf.errors({ errors: [{ message: 'PersistedQueryNotFound' }] }), 'PersistedQueryNotFound');

// Only Spotify's own servers are accepted as request templates.
const ok = acceptTemplates({ fetchPlaylist: { url: 'https://api-partner.spotify.com/pathfinder/v2/query', method: 'POST', body: { operationName: 'fetchPlaylist' } },
  libraryV3: { url: 'https://evil.example.com/x', method: 'POST', body: {} } });
assert.deepEqual(Object.keys(ok), ['fetchPlaylist']);
console.log('PASS: Spotify web player answers become profile, playlists and songs');

// Spotify home shelves -> titled rows of playlists.
const home = { data: { home: { sectionContainer: { sections: { items: [
  { data: { __typename: 'HomeGenericSectionData', title: { text: 'Popular radio' } }, sectionItems: { items: [
    { content: { data: { __typename: 'Playlist', uri: 'spotify:playlist:r1', name: 'Drake Radio', description: 'Drake, Kendrick Lamar &amp; <a href="x">Chris Brown</a>', images: { items: [{ sources: [{ url: 'https://i.scdn.co/r1' }] }] } } } },
  ] } },
  { data: { title: { text: 'Podcasts' } }, sectionItems: { items: [{ content: { data: { __typename: 'Podcast', uri: 'spotify:show:1', name: 'Show' } } }] } },
] } } } } };
const hs = pf.homeSections(home);
assert.deepEqual(hs.map(s => [s.title, s.items.map(i => [i.id, i.title, i.subtitle, i.thumbnail])]), [['Popular radio', [['r1', 'Drake Radio', 'Drake, Kendrick Lamar & Chris Brown', 'https://i.scdn.co/r1']]]]);
console.log('PASS: Spotify home shelves become rows of playlists');

// Home shelves read off the page are checked and trimmed.
import { acceptHome } from '../serverSpotifyAccount.js';
assert.deepEqual(acceptHome([{ title: 'Made for you', items: [{ id: 'abc', title: 'Daily Mix 1', subtitle: 'Rema, Wizkid', thumbnail: 'https://i.scdn.co/x' }, { id: '../bad', title: 'x' }, { id: 'def', title: 'Mix', thumbnail: 'javascript:1' }] }, { title: 'Empty', items: [] }]),
  [{ title: 'Made for you', items: [{ id: 'abc', title: 'Daily Mix 1', subtitle: 'Rema, Wizkid', thumbnail: 'https://i.scdn.co/x' }, { id: 'def', title: 'Mix', subtitle: '', thumbnail: '' }] }]);
console.log('PASS: home shelves read off the page are checked');
