// OwnMap map styles (v6). Layer button cycles: Hybrid, Satellite, Map, Terrain.
const LIBERTY = 'https://tiles.openfreemap.org/styles/liberty';
const VERSION = 'v9';
const SRC = {
  s2: { type: 'raster', tileSize: 256, maxzoom: 14,
        attribution: '<a href="https://s2maps.eu">Sentinel-2 cloudless - https://s2maps.eu</a> by <a href="https://eox.at">EOX IT Services GmbH</a> (Contains modified Copernicus Sentinel data 2016 &amp; 2017)',
        tiles: ['https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless_3857/default/g/{z}/{y}/{x}.jpg'] },
  usgs: { type: 'raster', tileSize: 128, maxzoom: 16, bounds: [-125, 24, -66, 50],
          attribution: 'USGS National Map (public domain)',
          tiles: ['https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer/tile/{z}/{y}/{x}'] },
};
const DEM = { type: 'raster-dem', encoding: 'terrarium', tileSize: 256, maxzoom: 15,
              attribution: 'Terrain: Mapzen / AWS Open Data',
              tiles: ['https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png'] };

const MODES = ['hybrid', 'satellite', 'streets', 'terrain'];
const LABEL = { hybrid: 'Hybrid', satellite: 'Satellite', streets: 'Map', terrain: 'Terrain' };

const GRADE = { 'raster-saturation': -0.05, 'raster-contrast': 0.08, 'raster-brightness-max': 0.95,
                'raster-resampling': 'linear', 'raster-fade-duration': 300 };

// Building volumes: light, neutral and see-through, so the photo underneath still supplies the
// roofs, yards and trees. A mapped "colour" is used when OpenStreetMap has one.
const HEIGHT = ['coalesce', ['get', 'render_height'], ['get', 'height'], 8];
const BASE = ['coalesce', ['get', 'render_min_height'], ['get', 'min_height'], 0];
const WALL = ['to-color', ['get', 'colour'],
  ['interpolate', ['linear'], HEIGHT, 0, ['rgb', 236, 232, 224], 20, ['rgb', 222, 223, 226],
   60, ['rgb', 203, 208, 216]]];

function imagery() {
  return [
    { id: 's2', type: 'raster', source: 's2', paint: GRADE },
    { id: 'usgs', type: 'raster', source: 'usgs', paint: GRADE },
  ];
}

// outline = thin white building outlines from zoom 13, so every shape shows even before it is tall.
function buildings(vsrc, outline) {
  const out = [];
  if (outline) {
    out.push({ id: 'ownmap-footprints', type: 'line', source: vsrc, 'source-layer': 'building', minzoom: 13,
               paint: { 'line-color': '#ffffff', 'line-opacity': 0.6, 'line-width': 0.8 } });
  }
  out.push({ id: 'ownmap-buildings', type: 'fill-extrusion', source: vsrc, 'source-layer': 'building', minzoom: 14,
             paint: { 'fill-extrusion-color': WALL, 'fill-extrusion-opacity': 0.55,
                      'fill-extrusion-vertical-gradient': true,
                      'fill-extrusion-height': HEIGHT, 'fill-extrusion-base': BASE } });
  // thin slate cap on top of every building, so roofs read differently from walls
  out.push({ id: 'ownmap-roofs', type: 'fill-extrusion', source: vsrc, 'source-layer': 'building', minzoom: 14,
             paint: { 'fill-extrusion-color': '#8d8a86', 'fill-extrusion-opacity': 0.45,
                      'fill-extrusion-height': HEIGHT,
                      'fill-extrusion-base': ['max', BASE, ['-', HEIGHT, 0.5]] } });
  return out;
}

async function buildStyle(mode) {
  const st = await (await fetch(LIBERTY)).json();
  st.sources.s2 = SRC.s2;
  st.sources.usgs = SRC.usgs;
  st.sources.dem = DEM;
  const vsrc = Object.keys(st.sources).find(k => st.sources[k].type === 'vector');
  if (!vsrc && window.showErr) showErr('no building data source in the map style');

  if (mode === 'streets' || mode === 'terrain') {
    // the full map; swap its plain 3D buildings for ours
    st.layers = st.layers.filter(l => l.type !== 'fill-extrusion');
    if (mode === 'terrain') {
      const relief = { id: 'ownmap-hillshade', type: 'hillshade', source: 'dem',
                       paint: { 'hillshade-exaggeration': 0.6, 'hillshade-shadow-color': '#6b5a45',
                                'hillshade-highlight-color': '#fffbe8', 'hillshade-accent-color': '#8a7a60' } };
      let i = st.layers.findIndex(l => l.type === 'line');
      st.layers.splice(i < 0 ? st.layers.length : i, 0, relief);
    }
    if (vsrc) {
      let j = st.layers.findIndex(l => l.type === 'symbol');
      st.layers.splice(j < 0 ? st.layers.length : j, 0, ...buildings(vsrc, false));
    }
    return st;
  }

  const out = imagery();
  if (mode === 'hybrid') {   // photos + roads, rivers, borders + building shapes + every label and icon
    out.push(...st.layers.filter(l => l.type === 'line' &&
      /^(transportation|boundary|waterway|aeroway)/.test(l['source-layer'] || '')));
    if (vsrc) out.push(...buildings(vsrc, true));
    out.push(...st.layers.filter(l => l.type === 'symbol'));
  }
  st.layers = out;           // satellite: photos only
  return st;
}

function applyLook(map, state) {
  try { map.setProjection({ type: state.globe ? 'globe' : 'mercator' }); } catch (e) {}
  if (!map.getSource('dem')) map.addSource('dem', DEM);
  try { map.setTerrain({ source: 'dem', exaggeration: 1.2 }); } catch (e) {}
  try { map.setLight({ anchor: 'map', position: [1.3, 200, 55], intensity: 0.5, color: '#fff6e0' }); } catch (e) {}
  try {
    map.setSky({ 'sky-color': '#8fcfe8', 'sky-horizon-blend': 0.5, 'horizon-color': '#eef3f6',
                 'horizon-fog-blend': 0.6, 'fog-color': '#e4eaee', 'fog-ground-blend': 0.5,
                 'atmosphere-blend': ['interpolate', ['linear'], ['zoom'], 0, 1, 10, 1, 12, 0] });
  } catch (e) {}
}

export async function createEarth(M, container, onStyleLoad) {
  const state = { mode: 'hybrid', globe: true, tilt: true };
  let spinning = true, auto = false;
  const map = new M.Map({
    container, style: await buildStyle(state.mode), center: [0, 20], zoom: 1.6, pitch: 0, maxPitch: 85,
    pixelRatio: Math.min(window.devicePixelRatio || 1, 2),
    canvasContextAttributes: { antialias: true },
    fadeDuration: 300, attributionControl: { compact: true },
  });
  const stopSpin = () => { spinning = false; };
  const spin = () => {
    if (!spinning || !state.globe || map.getZoom() > 3.5) return;
    const c = map.getCenter();
    map.easeTo({ center: [c.lng + 12, c.lat], duration: 1000, easing: t => t });
  };
  const glide = pitch => {
    auto = true;
    map.once('moveend', () => { auto = false; });
    map.easeTo({ pitch, duration: 900 });
  };
  ['mousedown', 'touchstart', 'wheel'].forEach(e => map.on(e, stopSpin));
  map.on('moveend', () => {
    spin();
    if (!state.tilt || auto) return;
    const z = map.getZoom(), p = map.getPitch();
    if (z >= 14.5 && p < 20) glide(60);
    else if (z < 12.5 && p > 5) glide(0);
  });
  map.once('load', spin);
  let shownErr = 0;
  map.on('error', e => {
    const src = e && e.sourceId;
    const msg = (e && e.error && e.error.message) || 'failed';
    if (shownErr < 3 && window.showErr && (src === 's2' || src === 'usgs' || !src)) {
      shownErr++; showErr((src ? 'imagery ' + src : 'map') + ': ' + msg);
    }
  });
  map.on('style.load', () => { applyLook(map, state); if (onStyleLoad) onStyleLoad(map); });

  const box = document.createElement('div');
  box.style.cssText = 'position:absolute;top:8px;left:8px;display:flex;flex-direction:column;gap:6px;z-index:5';
  const btn = fn => {
    const b = document.createElement('button');
    b.style.cssText = 'font:13px sans-serif;padding:7px 12px;border-radius:18px;border:0;background:#000b;color:#fff;text-align:left';
    b.onclick = fn; box.appendChild(b); return b;
  };
  const api = {
    map, state, stopSpin,
    async setMode(m) {
      if (!MODES.includes(m) || m === state.mode) return;
      const prev = state.mode;
      stopSpin(); state.mode = m;
      try { map.setStyle(await buildStyle(m), { diff: false }); }
      catch (e) { state.mode = prev; if (window.showErr) showErr('layer switch failed: ' + e); }
      refresh();
    },
    setGlobe(g) {
      state.globe = g;
      try { map.setProjection({ type: g ? 'globe' : 'mercator' }); } catch (e) {}
      refresh();
    },
    setTilt(t) {
      stopSpin(); state.tilt = t;
      if (!t) glide(0); else if (map.getZoom() >= 14.5) glide(60);
      refresh();
    },
  };
  const bMode = btn(() => api.setMode(MODES[(MODES.indexOf(state.mode) + 1) % MODES.length]));
  const bGlobe = btn(() => api.setGlobe(!state.globe));
  const bTilt = btn(() => api.setTilt(!state.tilt));
  function refresh() {
    bMode.textContent = 'Layer: ' + LABEL[state.mode];
    bGlobe.textContent = 'View: ' + (state.globe ? 'Globe' : 'Flat');
    bTilt.textContent = 'Tilt: ' + (state.tilt ? '3D' : '2D');
  }
  refresh();
  document.getElementById(container).appendChild(box);

  const dbg = document.createElement('div');
  dbg.style.cssText = 'position:absolute;bottom:8px;left:8px;z-index:5;font:11px monospace;color:#fff;background:#000a;padding:3px 6px;border-radius:6px;transition:opacity .6s';
  document.getElementById(container).appendChild(dbg);
  let hide;
  const upd = () => {
    let n = '-';
    try { n = map.getLayer('ownmap-buildings') ? map.queryRenderedFeatures({ layers: ['ownmap-buildings'] }).length : '-'; } catch (e) { n = 'err'; }
    dbg.textContent = 'z' + map.getZoom().toFixed(1) + ' pitch ' + Math.round(map.getPitch()) +
                      ' bldg ' + n + ' ' + state.mode + ' ' + VERSION;
    dbg.style.opacity = 1; clearTimeout(hide); hide = setTimeout(() => { dbg.style.opacity = 0; }, 5000);
  };
  map.on('moveend', upd);
  map.on('idle', upd);
  return api;
}
