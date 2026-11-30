// Song -> its official music video (musicVideo.js).
import assert from 'assert';
import { results, pick } from '../musicVideo.js';

const item = (id, title, sub, type) => ({
  musicResponsiveListItemRenderer: {
    playlistItemData: { videoId: id },
    overlay: { x: { watchEndpoint: { watchEndpointMusicSupportedConfigs: { watchEndpointMusicConfig: { musicVideoType: type } } } } },
    flexColumns: [
      { musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text: title }] } } },
      { musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text: sub }] } } },
    ],
  },
});

const r = results({ contents: [
  item('nAuiHB6azV0', 'The Weeknd, Madonna, Playboi Carti - Popular (Lyrics)', '7clouds', 'MUSIC_VIDEO_TYPE_UGC'),
  item('JXRN_LkCa_o', 'Loyal (feat. Lil Wayne & Tyga)', 'Chris Brown • 1.6B views', 'MUSIC_VIDEO_TYPE_OMV'),
  item('fYD7YsSRHOY', 'RATHER LIE', 'The Weeknd & Playboi Carti', 'MUSIC_VIDEO_TYPE_OMV'),
] });
assert.deepEqual(r.map(x => x.id), ['nAuiHB6azV0', 'JXRN_LkCa_o', 'fYD7YsSRHOY']);
assert.equal(pick(r, 'Loyal (feat. Lil Wayne & Tyga)', 'Chris Brown'), 'JXRN_LkCa_o');
assert.equal(pick(r, 'RATHER LIE', 'Playboi Carti, The Weeknd'), 'fYD7YsSRHOY');
assert.equal(pick(r, 'Popular', 'The Weeknd'), null); // only a lyrics upload
assert.equal(pick(r, 'Loyal', 'Drake'), null); // wrong artist
const r2 = results({ contents: [
  item('LYRICxxxxxx', 'Omo Ope (Lyric Video)', 'Asake • 2M views', 'MUSIC_VIDEO_TYPE_OMV'),
  item('VISUALxxxxx', 'Omo Ope (Official Visualizer)', 'Asake', 'MUSIC_VIDEO_TYPE_OMV'),
  item('REALVIDEOxx', 'Asake - Omo Ope (feat. Olamide) [Official Video]', 'Asake • 30M views', 'MUSIC_VIDEO_TYPE_OMV'),
] });
assert.equal(pick(r2, 'Omo Ope (feat. Olamide)', 'Asake'), 'REALVIDEOxx'); // not the lyric video or visualizer
assert.equal(pick(r2.slice(0, 2), 'Omo Ope (feat. Olamide)', 'Asake'), null); // only lyric/visualizer: no video swap
assert.equal(pick(results({ contents: [item('LIVEVERSION', 'Essence (Live)', 'Wizkid', 'MUSIC_VIDEO_TYPE_OMV')] }), 'Essence (Live)', 'Wizkid'), 'LIVEVERSION'); // the song is the live one
console.log('PASS: songs find their official music video (not lyric uploads or other artists)');
