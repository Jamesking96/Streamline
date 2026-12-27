// Streamline helper, TV only: the TV Navigation Designer's connections, on YouTube's TV pages.
//
// 1. ZONES says which parts of each YouTube TV page are which "zones" and "items" (the same ids
//    the designer shows). exportPage() describes the open page in the designer's format.
// 2. The follow engine applies the connections in tv_navigation.json (format "tv-nav/1", sent by
//    the designer to the app): same rules as the designer's engine.js and HomeTunes' tv_nav.dart.
//    YouTube's TV pages ignore focus moved from outside, so a connection is followed by asking the
//    app to press real remote keys until focus is where the connection says.
//
// Loaded before content.js, which owns the channel to the app and calls tvNav.* from it.

const tvNav = (() => {
  const SCREEN_W = 960, SCREEN_H = 540;   // the designer's TV screen

  // ---- Zones -------------------------------------------------------------------------------

  const slug = (s) => (s || "").toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "");

  function labelOf(el) {
    const aria = el.getAttribute("aria-label") || el.querySelector("[aria-label]")?.getAttribute("aria-label");
    const text = (aria || el.textContent || "").replace(/\s+/g, " ").trim();
    return text.slice(0, 40);
  }

  // Each zone: a root selector, and how to find its items (and their ids) inside it.
  const MENU = {
    id: "menu", label: "Menu", root: "ytlr-guide-response", shared: true,
    items: "ytlr-guide-entry-renderer",
    itemId: (el, i) => slug(labelOf(el)) || "entry-" + (i + 1),
  };
  const SEARCH_BAR = {
    id: "search-bar", label: "Search bar", root: "ytlr-search-bar",
    items: "ytlr-search-voice, ytlr-search-text-box",
    itemId: (el) => (el.tagName.toLowerCase() === "ytlr-search-voice" ? "voice" : "text"),
  };
  const ROWS = {
    id: "rows", label: "Rows", root: "ytlr-tv-surface-content-renderer ytlr-section-list-renderer",
    items: ":scope > ytlr-shelf-renderer, :scope > ytlr-feed-nudge-renderer, :scope > ytlr-tv-masthead-renderer",
    itemId: (el, i) => "row-" + (i + 1),
  };

  const PAGES = {
    browse: { title: "Home", zones: [MENU, SEARCH_BAR, ROWS], start: "rows" },
    search: {
      title: "Search", start: "keyboard", zones: [MENU,
        { id: "voice", label: "Voice search", root: "ytlr-search-container ytlr-search-voice" },
        { id: "text", label: "Search box", root: "ytlr-search-container ytlr-search-text-box" },
        { id: "suggestions", label: "Suggestions", root: "ytlr-search-suggestion-list",
          items: "ytlr-search-suggestions-chip", itemId: (el, i) => "suggestion-" + (i + 1) },
        { id: "keyboard", label: "Keyboard", root: "ytlr-search-keyboard" },
        { id: "results", label: "Results", root: "ytlr-search-results",
          items: "ytlr-shelf-renderer", itemId: (el, i) => "row-" + (i + 1) },
      ],
    },
    watch: {
      title: "Watching", start: "controls", zones: [
        { id: "controls", label: "Player buttons", root: "ytlr-transport-controls-renderer, ytlr-player-controls",
          items: "ytlr-button-renderer, ytlr-toggle-button-renderer",
          itemId: (el, i) => slug(labelOf(el)) || "button-" + (i + 1) },
        { id: "progress", label: "Progress bar", root: "ytlr-progress-bar" },
        { id: "up-next", label: "More videos", root: "ytlr-watch-next, ytlr-overlay-panel-renderer ytlr-horizontal-list-renderer",
          items: "ytlr-tile-renderer", itemId: (el, i) => "video-" + (i + 1) },
      ],
    },
  };

  /** Which page is open: "browse" (Home and the menu's other pages), "search" or "watch". */
  function pageType() {
    const h = location.hash || "";
    if (h.startsWith("#/search")) return "search";
    if (h.startsWith("#/watch")) return "watch";
    if (document.querySelector("ytlr-account-selector")) return null;   // the "Who's watching" picker
    return "browse";
  }

  /** Page id for the designer: menu pages are named after the menu entry that's on. */
  function pageId() {
    const type = pageType();
    if (type !== "browse") return type;
    const h = location.hash || "";
    if (h === "#/" || h === "" || h.startsWith("#/?")) return "home";
    const on = document.querySelector("ytlr-guide-entry-renderer [aria-selected='true'], ytlr-guide-entry-renderer.selected");
    const name = on ? slug(labelOf(on.closest("ytlr-guide-entry-renderer"))) : "";
    return name || "browse";
  }

  function visible(el) {
    const r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }

  /** The open page's zones, each with its element and items. */
  function zones() {
    const type = pageType();
    if (!type) return [];
    const out = [];
    for (const spec of PAGES[type].zones) {
      const el = Array.from(document.querySelectorAll(spec.root)).find(visible);
      if (!el) continue;
      let items = [];
      if (spec.items) {
        items = Array.from(el.querySelectorAll(spec.items)).filter(visible)
          .map((it, i) => ({ id: spec.itemId(it, i), label: labelOf(it), el: it }));
      }
      out.push({ spec, id: spec.id, el, items });
    }
    return out;
  }

  /** Where focus is: its zone and item (either can be missing). */
  function locate(zs) {
    const a = document.activeElement;
    if (!a) return null;
    for (const z of zs) {
      if (!z.el.contains(a)) continue;
      const item = z.items.find((it) => it.el.contains(a)) || null;
      return { zone: z, item };
    }
    return null;
  }

  // ---- Export for the designer ---------------------------------------------------------------

  function rectOf(el) {
    const r = el.getBoundingClientRect();
    const s = SCREEN_W / window.innerWidth;
    const x = Math.max(0, Math.round(r.x * s)), y = Math.max(0, Math.round(r.y * s));
    return [x, y, Math.round(Math.min(r.right * s, SCREEN_W) - x), Math.round(r.bottom * s - y)];
  }

  function exportPage() {
    const type = pageType();
    if (!type) return null;
    const zs = zones();
    const here = locate(zs);
    let height = SCREEN_H;
    const page = {
      id: pageId(), title: type === "browse" ? (pageId() === "home" ? "Home" : labelOf(
        document.querySelector("ytlr-guide-entry-renderer [aria-selected='true']") || document.body) || "Menu page")
        : PAGES[type].title,
      group: "YouTube TV",
      start: here ? here.zone.id : PAGES[type].start,
      zones: zs.map((z) => {
        const zr = rectOf(z.el);
        height = Math.max(height, Math.min(zr[1] + zr[3], 2000));
        const zone = { id: z.id, label: z.spec.label, rect: zr };
        if (z.spec.shared) zone.shared = true;
        if (z.items.length) {
          zone.items = z.items.map((it) => ({ id: it.id, label: it.label || it.id, rect: rectOf(it.el), kind: "button" }));
        }
        return zone;
      }),
    };
    page.height = SCREEN_H;   // the screenshot is one screen
    return page;
  }

  // ---- Following connections -------------------------------------------------------------

  // Only YouTube's TV interface (youtube.com/tv); the phone site gets none of this.
  const ON_TV = location.pathname.startsWith("/tv");

  let nav = null;          // tv_navigation.json
  let usesLast = false;    // any connection lands on "last", so focus has to be tracked
  let debug = false;       // log every key press to the app (development only)
  let pressKey = null;     // (key) => asks the app to press a remote key: up/down/left/right/back
  let seeking = false;     // true while we're pressing keys ourselves
  const lastItem = {};     // zone id -> item id last focused, for "land": "last"

  const KEYS = { ArrowUp: "up", ArrowDown: "down", ArrowLeft: "left", ArrowRight: "right",
                 Escape: "back", GoBack: "back", BrowserBack: "back" };

  function linksFor(page) {
    return (nav && nav.pages && nav.pages[page] && nav.pages[page].links) || {};
  }

  function center(r) { return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; }

  /** Is there another item of the zone in direction dir from the focused one? */
  function itemThatWay(zone, item, dir) {
    if (!item) return false;
    const c = center(item.el.getBoundingClientRect());
    return zone.items.some((it) => {
      if (it === item) return false;
      const o = center(it.el.getBoundingClientRect());
      return dir === "up" ? o.y < c.y - 4 : dir === "down" ? o.y > c.y + 4
           : dir === "left" ? o.x < c.x - 4 : o.x > c.x + 4;
    });
  }

  /** The element a link points at on this page, or null when it isn't here (then the link is ignored). */
  function resolve(to, land, zs) {
    const [zoneId, itemId] = to.split("/");
    const zone = zs.find((z) => z.id === zoneId);
    if (!zone) return null;
    if (itemId) {
      const it = zone.items.find((i) => i.id === itemId);
      return it ? { zone, item: it, el: it.el } : null;
    }
    if (land === "first" && zone.items.length) return { zone, item: zone.items[0], el: zone.items[0].el };
    if (land === "last" && zone.items.length) {
      const it = zone.items.find((i) => i.id === lastItem[zone.id]) || zone.items[0];
      return { zone, item: it, el: it.el };
    }
    return { zone, item: null, el: zone.el };   // nearest: anywhere in the zone
  }

  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  function waitForFocusChange(before, ms) {
    return new Promise((resolve) => {
      const t0 = Date.now();
      const tick = () => {
        if (document.activeElement !== before || Date.now() - t0 > ms) resolve();
        else setTimeout(tick, 30);
      };
      tick();
    });
  }

  /** Press remote keys until focus is inside the target. Gives up when focus stops moving. */
  async function seek(target, firstDir) {
    seeking = true;
    try {
      let dir = firstDir;
      let stuck = 0;
      for (let step = 0; step < 16; step++) {
        const a = document.activeElement;
        if (a && target.el.contains(a)) return true;
        const from = a ? a.getBoundingClientRect() : { x: 0, y: 0, width: 0, height: 0 };
        if (step > 0 || !dir) {
          const tr = target.el.getBoundingClientRect();
          const f = center(from), t = center(tr);
          // Head along whichever axis is further off; inside the target's band on one axis, use the other
          const dx = t.x - f.x, dy = t.y - f.y;
          const insideX = f.x >= tr.x && f.x <= tr.right, insideY = f.y >= tr.y && f.y <= tr.bottom;
          if (insideY || (!insideX && Math.abs(dx) > Math.abs(dy))) dir = dx < 0 ? "left" : "right";
          else dir = dy < 0 ? "up" : "down";
          if (stuck === 1) dir = (dir === "left" || dir === "right") ? (dy < 0 ? "up" : "down") : (dx < 0 ? "left" : "right");
        }
        pressKey(dir);
        await waitForFocusChange(a, 400);
        await sleep(40);
        if (document.activeElement === a) { if (++stuck > 1) return false; } else stuck = 0;
      }
      return false;
    } finally {
      seeking = false;
    }
  }

  let log = () => {};

  function onKey(e) {
    if (seeking || !nav || !pressKey) return;
    const key = KEYS[e.key];
    if (!key) return;
    // Cheap checks first: most presses are on pages with no connections, and then the page
    // mustn't be measured at all (measuring forces a layout on every press, which is slow on a TV).
    const page = pageId();
    if (!page) return;
    const links = linksFor(page);
    if (!Object.keys(links).length) return;
    const zs = zones();
    const here = locate(zs);
    if (debug) log(`key ${key} on ${page}: ` + (here ? here.zone.id + (here.item ? "/" + here.item.id : "") : "focus not in a zone"));
    if (!here) return;

    // 1. The item's own link. 2./3. Move inside the zone first, else the zone's link.
    let link = here.item ? links[here.zone.id + "/" + here.item.id]?.[key] : null;
    if (!link) {
      const zoneLink = links[here.zone.id]?.[key];
      if (zoneLink && key !== "back" && itemThatWay(here.zone, here.item, key)) return;   // YouTube moves along
      link = zoneLink;
    }
    if (!link || !link.to) return;   // 5. what YouTube always does

    if (link.to === "@stay") { e.preventDefault(); e.stopImmediatePropagation(); return; }
    if (link.to === "@back") {
      if (key === "back") return;    // Back already goes back
      e.preventDefault(); e.stopImmediatePropagation();
      pressKey("back");
      return;
    }
    const target = resolve(link.to, link.land || "nearest", zs);
    if (!target) { if (debug) log(`  link to ${link.to}: not on this page`); return; }
    e.preventDefault(); e.stopImmediatePropagation();
    if (debug) log(`  following link to ${link.to}`);
    seek(target, key === "back" ? null : key).then((ok) => { if (debug) log(`  ${ok ? "arrived" : "couldn't reach"} ${link.to}`); });
  }

  // Remember the last item used in each zone (for "land": "last"). Only when a connection needs
  // it, and after the move has been drawn rather than in the middle of it.
  let focusTimer = 0;
  function onFocus() {
    if (!usesLast || seeking) return;
    clearTimeout(focusTimer);
    focusTimer = setTimeout(() => {
      const here = locate(zones());
      if (here && here.item) lastItem[here.zone.id] = here.item.id;
    }, 250);
  }

  if (ON_TV) {
    window.addEventListener("keydown", onKey, true);
    document.addEventListener("focusin", onFocus, true);
  }

  return {
    exportPage,
    setNav(data) {
      nav = data;
      usesLast = JSON.stringify(data || {}).includes('"land":"last"');
    },
    setDebug(on) { debug = !!on; },
    setPress(fn) { pressKey = fn; },
    setLog(fn) { log = fn; },
  };
})();
