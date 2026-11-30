// Parsers for signed-in YouTube Music responses (serverYtmAccount.js), on trimmed real-shaped samples.
import assert from 'assert';
import { parsePlaylists, parseTracks, parseContinuation, parseAccount, ytmHeaders } from '../serverYtmAccount.js';

const artist = (name) => ({ text: name, navigationEndpoint: { browseEndpoint: { browseEndpointContextSupportedConfigs: { browseEndpointContextMusicConfig: { pageType: 'MUSIC_PAGE_TYPE_ARTIST' } } } } });
const album = (name) => ({ text: name, navigationEndpoint: { browseEndpoint: { browseEndpointContextSupportedConfigs: { browseEndpointContextMusicConfig: { pageType: 'MUSIC_PAGE_TYPE_ALBUM' } } } } });

const library = { contents: { singleColumnBrowseResultsRenderer: { tabs: [{ tabRenderer: { content: { sectionListRenderer: { contents: [{ gridRenderer: { items: [
  { musicTwoRowItemRenderer: { title: { runs: [{ text: 'Liked Music' }] }, subtitle: { runs: [{ text: 'Auto playlist' }] }, navigationEndpoint: { browseEndpoint: { browseId: 'VLLM' } }, thumbnailRenderer: { musicThumbnailRenderer: { thumbnail: { thumbnails: [{ url: 'a' }, { url: 'big' }] } } } } },
  { musicTwoRowItemRenderer: { title: { runs: [{ text: 'rap' }] }, subtitle: { runs: [{ text: 'Playlist • 25 songs' }] }, navigationEndpoint: { browseEndpoint: { browseId: 'VLPL123' } } } },
  { musicTwoRowItemRenderer: { title: { runs: [{ text: 'An album' }] }, navigationEndpoint: { browseEndpoint: { browseId: 'MPREb_x' } } } },
] } }] } } } }] } } };
const pls = parsePlaylists(library);
assert.deepEqual(pls.map(p => [p.id, p.title]), [['LM', 'Liked Music'], ['PL123', 'rap']]);
assert.equal(pls[0].thumbnail, 'big');

const playlist = { contents: { x: { musicPlaylistShelfRenderer: { contents: [
  { musicResponsiveListItemRenderer: { playlistItemData: { videoId: 'abcdefghijk' },
    flexColumns: [
      { musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text: 'WNBA' }] } } },
      { musicResponsiveListItemFlexColumnRenderer: { text: { runs: [artist('Drake'), { text: ' & ' }, artist('PARTYNEXTDOOR'), { text: ' • ' }, album('$ome $exy $ongs 4 U')] } } },
    ],
    fixedColumns: [{ musicResponsiveListItemFixedColumnRenderer: { text: { runs: [{ text: '2:58' }] } } }] } },
  { musicResponsiveListItemRenderer: { overlay: { a: { watchEndpoint: { videoId: 'zyxwvutsrqp' } } },
    flexColumns: [{ musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text: 'Essence' }] } } }, { musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text: 'Wizkid' }] } } }] } },
], continuations: [{ nextContinuationData: { continuation: 'TOKEN1' } }] } } } };
const tracks = parseTracks(playlist);
assert.equal(tracks.length, 2);
assert.deepEqual([tracks[0].id, tracks[0].title, tracks[0].artist, tracks[0].album, tracks[0].durationSeconds], ['abcdefghijk', 'WNBA', 'Drake, PARTYNEXTDOOR', '$ome $exy $ongs 4 U', 178]);
assert.deepEqual([tracks[1].id, tracks[1].artist], ['zyxwvutsrqp', 'Wizkid']);
assert.equal(parseContinuation(playlist), 'TOKEN1');
assert.equal(parseContinuation({ x: { continuationItemRenderer: { continuationEndpoint: { continuationCommand: { token: 'T2' } } } } }), 'T2');

assert.deepEqual(parseAccount({ actions: [{ openPopupAction: { popup: { multiPageMenuRenderer: { header: { activeAccountHeaderRenderer: { accountName: { runs: [{ text: 'Papa' }] }, accountPhoto: { thumbnails: [{ url: 'p1' }, { url: 'p2' }] } } } } } } }] }), { name: 'Papa', photo: 'p2', handle: '' });

const h = ytmHeaders({ cookie: 'a=1; SAPISID=secret123; b=2', visitorData: 'V', authUser: '1' });
assert.match(h.Authorization, /^SAPISIDHASH \d+_[0-9a-f]{40}$/);
assert.equal(h['X-Goog-AuthUser'], '1');
console.log('PASS: YouTube Music account parsing (playlists, tracks, continuation, account, signed headers)');

import { parseHome } from '../serverYtmAccount.js';
const home = { contents: { s: [
  { musicCarouselShelfRenderer: { header: { musicCarouselShelfBasicHeaderRenderer: { title: { runs: [{ text: 'Quick picks' }] } } }, contents: [
    { musicResponsiveListItemRenderer: { playlistItemData: { videoId: 'abcdefghijk' }, flexColumns: [{ musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text: 'Essence' }] } } }, { musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text: 'Wizkid' }] } } }] } },
  ] } },
  { musicCarouselShelfRenderer: { header: { musicCarouselShelfBasicHeaderRenderer: { title: { runs: [{ text: 'Mixed for you' }] } } }, contents: [
    { musicTwoRowItemRenderer: { title: { runs: [{ text: 'My Supermix' }] }, subtitle: { runs: [{ text: 'Burna Boy, Rema' }] }, navigationEndpoint: { browseEndpoint: { browseId: 'VLRDTMAK5uy_x' } } } },
    { musicTwoRowItemRenderer: { title: { runs: [{ text: 'Made in Lagos' }] }, navigationEndpoint: { browseEndpoint: { browseId: 'MPREb_abc' } } } },
    { musicTwoRowItemRenderer: { title: { runs: [{ text: 'Rema' }] }, navigationEndpoint: { browseEndpoint: { browseId: 'UCxyz' } } } },
  ] } },
] } };
const secs = parseHome(home);
assert.deepEqual(secs.map(s => [s.title, s.items.map(i => i.kind + ':' + i.id)]), [
  ['Quick picks', ['song:abcdefghijk']],
  ['Mixed for you', ['playlist:RDTMAK5uy_x', 'album:MPREb_abc', 'artist:UCxyz']],
]);
console.log('PASS: YouTube Music home shelves (songs, playlists, albums, artists)');

// Album songs get the album's artist, title and cover (album rows don't list the artist).
import { parseAlbumHeader, withAlbumHeader } from '../serverYtmAccount.js';
{
  const artistRun = (name) => ({ text: name, navigationEndpoint: { browseEndpoint: { browseEndpointContextSupportedConfigs: { browseEndpointContextMusicConfig: { pageType: 'MUSIC_PAGE_TYPE_ARTIST' } } } } });
  const page = { header: { musicResponsiveHeaderRenderer: { title: { runs: [{ text: 'Graduation' }] }, straplineTextOne: { runs: [artistRun('Kanye West')] },
    thumbnail: { musicThumbnailRenderer: { thumbnail: { thumbnails: [{ url: 'small' }, { url: 'https://yt3.googleusercontent.com/cover' }] } } } } } };
  const h = parseAlbumHeader(page);
  assert.deepEqual(h, { title: 'Graduation', artist: 'Kanye West', cover: 'https://yt3.googleusercontent.com/cover' });
  const [t] = withAlbumHeader([{ id: 'abcdefghijk', title: 'Good Morning', artist: 'Unknown Artist', album: '', thumbnail: 'https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg' }], h);
  assert.deepEqual([t.artist, t.album, t.thumbnail], ['Kanye West', 'Graduation', 'https://yt3.googleusercontent.com/cover']);
  console.log('PASS: album songs get the album artist, title and cover');
}
