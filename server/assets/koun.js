// koun dashboard: folded sections, the agenda's selected day, live updates, and form errors.
// Forms are sent by htmx; once one succeeds, or when the server announces a change on /api/events, the
// page's <main> is fetched again and replaced. Without JavaScript, every form still works.
(() => {
  const main = () => document.querySelector("main");

  // Folded sections stay folded across reloads.
  const restoreFolds = (root) => {
    for (const section of root.querySelectorAll("details[data-fold]")) {
      const key = "koun.fold." + section.dataset.fold;
      if (localStorage.getItem(key) === "closed") section.open = false;
      section.addEventListener("toggle", () => localStorage.setItem(key, section.open ? "open" : "closed"));
    }
  };

  // Agenda: the day in the address (#j-2027-01-05) is shown beside the grid, and outlined in it. Without
  // one, or when it is not in the weeks shown, the default day (today) is.
  const DAY_LINK = '.cal-grid a[href^="#j-"]';
  const selectDay = (hash = location.hash) => {
    const days = [...document.querySelectorAll(".day-detail")];
    const picked = days.find((day) => "#" + day.id === hash);
    const shown = picked || days.find((day) => day.classList.contains("default"));
    for (const day of days) day.classList.toggle("selected", day === picked);
    for (const link of document.querySelectorAll(DAY_LINK)) {
      link.toggleAttribute("aria-current", !!shown && link.getAttribute("href") === "#" + shown.id);
    }
  };
  addEventListener("hashchange", () => selectDay());

  // On a phone, the day's detail is a drawer that comes up from the bottom, over the agenda. Opening it adds
  // an entry to the history, so that the back button closes it.
  const compact = matchMedia("(max-width: 62rem)");
  const drawerShown = () => document.body.classList.contains("drawer-open");
  const showDrawer = (open) => {
    if (open && !document.querySelector(".drawer-backdrop")) {
      const backdrop = document.createElement("div");
      backdrop.className = "drawer-backdrop";
      backdrop.addEventListener("click", () => closeDrawer());
      document.body.append(backdrop);
    }
    if (open && !drawerShown()) document.querySelector(".day-panel")?.scrollTo(0, 0);
    document.body.classList.toggle("drawer-open", open);
  };
  const openDrawer = (hash) => {
    history.replaceState(history.state, "", hash);
    selectDay(hash);
    history.pushState({ drawer: true }, "", hash);
    showDrawer(true);
    document.querySelector(".drawer-close")?.focus({ preventScroll: true });
  };
  const closeDrawer = () => {
    if (history.state?.drawer) history.back();
    else showDrawer(false);
  };
  document.addEventListener("keydown", (event) => event.key === "Escape" && drawerShown() && closeDrawer());

  document.addEventListener("click", (event) => {
    if (event.target.closest(".drawer-close")) return closeDrawer();
    const link = event.target.closest(DAY_LINK);
    if (!link || event.button !== 0 || event.metaKey || event.ctrlKey) return;
    if (compact.matches) {
      event.preventDefault();
      openDrawer(link.getAttribute("href"));
    } else {
      // Right away, in the same frame as the address change.
      selectDay(link.getAttribute("href"));
    }
  });

  const setUp = (root) => {
    restoreFolds(root);
    selectDay();
    fitDays(root);
    prefetchWeeks();
  };

  // Not while the user is typing an answer or listening to a message: that would wipe it out.
  const inUse = () => {
    const root = main();
    if (!root) return false;
    const field = document.activeElement;
    if (field && root.contains(field) && field.matches("input, textarea") && field.value.trim() !== "") return true;
    return [...root.querySelectorAll("audio")].some((audio) => !audio.paused);
  };

  let timer;
  let running = false;
  let wanted = false;
  const schedule = (delay = 300) => {
    clearTimeout(timer);
    timer = setTimeout(refresh, delay);
  };

  // The address of what <main> shows, without the selected day.
  const here = () => location.pathname + location.search;
  let shown = here();

  // A page of the dashboard, parsed; null when it cannot be shown in place.
  const fetchPage = async (url) => {
    const response = await fetch(url, { cache: "no-store" });
    if (response.redirected && new URL(response.url).pathname === "/login") {
      location.assign("/login");
      return null;
    }
    if (!response.ok) return null;
    const page = new DOMParser().parseFromString(await response.text(), "text/html");
    return page.querySelector("main") ? page : null;
  };

  // Puts a copy of the page's <main> in place of the current one, keeping what the user opened or folded.
  // A copy: the page may be cached, to be shown again.
  const swapMain = (page) => {
    const source = page.querySelector("main");
    const current = main();
    if (!source || !current) return;
    const fresh = document.importNode(source, true);
    const open = new Map([...current.querySelectorAll("details[id]")].map((d) => [d.id, d.open]));
    for (const details of fresh.querySelectorAll("details[id]")) {
      if (open.has(details.id)) details.open = open.get(details.id);
    }
    current.replaceWith(fresh);
    document.title = page.title;
    shown = here();
    htmx.process(fresh);
    setUp(fresh);
  };

  // Not while the weeks of the agenda are scrolling: the reload waits for them to land.
  let slide = null;

  const refresh = async () => {
    if (running || slide || inUse()) {
      wanted = true;
      return;
    }
    running = true;
    wanted = false;
    try {
      const page = await fetchPage(location.href);
      if (slide) wanted = true;
      else if (page) swapMain(page);
    } catch {
      // Offline for a moment: the next change or reconnection tries again.
    } finally {
      running = false;
      if (wanted && !inUse()) schedule();
    }
  };

  // Week view: the items of a day follow each other along its row. Those that do not fit are hidden, and
  // the last chip counts them.
  const fitDays = (root) => {
    for (const evs of root.querySelectorAll(".day .evs")) {
      const chips = [...evs.querySelectorAll(".ev")];
      const more = evs.querySelector(".ev-more");
      if (!more) continue;
      for (const chip of chips) chip.hidden = false;
      more.hidden = true;
      const fits = (element) => element.offsetTop + element.offsetHeight <= evs.clientHeight + 1;
      let hidden = 0;
      for (const chip of chips) {
        if (!fits(chip)) {
          chip.hidden = true;
          hidden++;
        }
      }
      if (!hidden) continue;
      more.hidden = false;
      const visible = chips.filter((chip) => !chip.hidden);
      do {
        more.textContent = "+" + hidden;
        if (fits(more) || !visible.length) break;
        visible.pop().hidden = true;
        hidden++;
      } while (true);
    }
  };
  let resizing;
  addEventListener("resize", () => {
    clearTimeout(resizing);
    resizing = setTimeout(() => fitDays(document), 100);
  });

  // Agenda: other weeks scroll in, instead of a new page. The grid becomes a strip of weeks behind a frame.
  // Each click adds the weeks it needs to the strip and turns the scroll towards them from wherever it is,
  // so clicking again before it ends keeps it going, smoothly. On a phone, a swipe moves the strip too.
  const DAY_MS = 24 * 3600 * 1000;
  const addDays = (day, days) => new Date(Date.parse(day) + days * DAY_MS).toISOString().slice(0, 10);
  const mondayOf = (day) => addDays(day, -((new Date(Date.parse(day)).getUTCDay() + 6) % 7));
  const weeksUrl = (start, grid) =>
    "/agenda?vue=" + grid.dataset.view + (start === grid.dataset.today ? "" : "&depuis=" + start);

  // Pages of weeks already fetched, for a minute or until something changes.
  const pages = new Map();
  const loadPage = (url) => {
    for (const [key, entry] of pages) if (Date.now() - entry.at > 60_000) pages.delete(key);
    if (!pages.has(url)) {
      const entry = { at: Date.now(), page: null, loaded: null };
      entry.page = fetchPage(url).catch(() => null);
      entry.page.then((loaded) => (loaded ? (entry.loaded = loaded) : pages.delete(url)));
      pages.set(url, entry);
    }
    return pages.get(url).page;
  };

  // How far ‹ and › move, in weeks.
  const stepWeeks = () => Math.abs(Number(document.querySelector(".cal-toolbar a[data-weeks]")?.dataset.weeks || 0));

  // The weeks on either side, so that the next click or swipe starts at once.
  const prefetchWeeks = () => {
    const grid = document.querySelector(".cal-grid[data-start]");
    if (!grid) return;
    for (const weeks of [-stepWeeks(), stepWeeks()]) loadPage(weeksUrl(addDays(grid.dataset.start, weeks * 7), grid));
  };

  // Where the last click is heading, while the weeks scroll.
  let heading = null;
  let requested = 0;
  let shownRequest = 0;

  const weekRow = (grid, week) => grid.querySelector(`.wk[data-week="${week}"]`);
  // A week of the grid: its `.wk`, then its seven days.
  const rowCells = (number) => {
    const cells = [number];
    for (let cell = number.nextElementSibling; cell && !cell.classList.contains("wk"); cell = cell.nextElementSibling) {
      cells.push(cell);
    }
    return cells;
  };
  const offsetOf = (element) => new DOMMatrixReadOnly(getComputedStyle(element).transform).m42;

  // The title, the links and the day beside the grid. The buttons themselves stay: replaced while being
  // pressed, they would lose the click.
  const showWeeksAround = (page) => {
    const toolbar = document.querySelector(".cal-toolbar");
    const freshToolbar = page.querySelector(".cal-toolbar");
    toolbar.querySelector("h1").textContent = freshToolbar.querySelector("h1").textContent;
    const links = [...freshToolbar.querySelectorAll("a")];
    toolbar.querySelectorAll("a").forEach((link, index) => link.setAttribute("href", links[index].getAttribute("href")));
    const panel = document.importNode(page.querySelector(".day-panel"), true);
    document.querySelector(".day-panel").replaceWith(panel);
    htmx.process(panel);
    document.title = page.title;
  };

  // The weeks in place: the page's grid replaces the strip, or the grid.
  const land = (page) => {
    const grid = document.importNode(page.querySelector(".cal-grid[data-start]"), true);
    (document.querySelector(".cal-frame") || document.querySelector(".cal-grid[data-start]")).replaceWith(grid);
    showWeeksAround(page);
    shown = here();
    selectDay();
    fitDays(grid);
    prefetchWeeks();
  };

  // The grid, as a strip that can move behind a frame of its height.
  const startSlide = () => {
    if (!slide) {
      const grid = document.querySelector(".cal-grid[data-start]");
      const frame = document.createElement("div");
      frame.className = "cal-frame";
      frame.style.height = grid.offsetHeight + "px";
      grid.replaceWith(frame);
      frame.append(grid);
      slide = { strip: grid, animation: null };
    }
    return slide.strip;
  };

  // Stops the strip where it is. Returns where that is.
  const holdStrip = () => {
    const { strip } = slide;
    const at = offsetOf(strip);
    slide.animation?.cancel();
    slide.animation = null;
    strip.style.transform = `translateY(${at}px)`;
    return at;
  };

  // Stops the strip, then adds the page's missing weeks in date order without moving what is on screen.
  // Returns where the strip now is.
  const addWeeks = (page) => {
    const { strip } = slide;
    const at = holdStrip();
    const anchor = strip.firstElementChild;
    const anchorTop = anchor.offsetTop;
    const added = [];
    for (const number of page.querySelectorAll(".cal-grid .wk[data-week]")) {
      const week = number.dataset.week;
      if (weekRow(strip, week)) continue;
      const cells = rowCells(number).map((cell) => document.importNode(cell, true));
      const after = [...strip.querySelectorAll(".wk[data-week]")].find((other) => other.dataset.week > week);
      if (after) after.before(...cells);
      else strip.append(...cells);
      added.push(...cells);
    }
    const now = at - (anchor.offsetTop - anchorTop);
    strip.style.transform = `translateY(${now}px)`;
    if (added.length) selectDay();
    fitDays(strip);
    return now;
  };

  const glide = (from, to, duration = 450) => {
    const animation = slide.strip.animate([{ transform: `translateY(${from}px)` }, { transform: `translateY(${to}px)` }], {
      duration,
      easing: "cubic-bezier(.2, .75, .25, 1)",
      fill: "forwards",
    });
    slide.animation = animation;
    return animation;
  };

  const scrollWeeks = (page, request) => {
    const next = page.querySelector(".cal-grid[data-start]");
    if (!next || !page.querySelector(".cal-toolbar") || !page.querySelector(".day-panel")) {
      throw new Error("no weeks in the page");
    }
    const grid = document.querySelector(".cal-grid[data-start]");
    if (!grid || grid.dataset.view !== next.dataset.view || matchMedia("(prefers-reduced-motion: reduce)").matches) {
      if (request === requested) {
        heading = null;
        if (slide) {
          slide.animation?.cancel();
          slide = null;
        }
        land(page);
      }
      return;
    }
    showWeeksAround(page);
    startSlide();
    const from = addWeeks(page);
    const animation = glide(from, -weekRow(slide.strip, next.dataset.start).offsetTop);
    animation.finished.then(
      () => {
        if (slide?.animation !== animation) return;
        slide = null;
        if (request === requested) heading = null;
        land(page);
        if (wanted && !inUse()) schedule();
      },
      () => {}, // Replaced by a later click, or a swipe.
    );
  };

  const showWeeks = async (start, url, push) => {
    heading = start;
    if (push) history.pushState(null, "", url);
    shown = here();
    const request = ++requested;
    const page = await loadPage(url);
    // A later click already got its weeks.
    if (request < shownRequest) return;
    if (!page) {
      if (request === requested) location.assign(url);
      return;
    }
    shownRequest = request;
    try {
      scrollWeeks(page, request);
    } catch {
      // Lost track of the weeks: load them the plain way.
      location.assign(url);
    }
  };

  // Moves by `weeks` from where the weeks are heading; 0 is back to today.
  const moveWeeks = (weeks) => {
    const grid = slide?.strip || document.querySelector(".cal-grid[data-start]");
    const start = weeks ? addDays(heading ?? grid.dataset.start, weeks * 7) : grid.dataset.today;
    showWeeks(start, weeksUrl(start, grid), true);
  };

  document.addEventListener("click", (event) => {
    const link = event.target.closest(".cal-toolbar a[data-weeks]");
    if (!link || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    if (!document.querySelector(".cal-grid[data-start]")) return;
    event.preventDefault();
    moveWeeks(Number(link.dataset.weeks));
  });

  // Back and forward: between weeks, or the drawer. Picking a day only changes the hash: nothing to load.
  addEventListener("popstate", () => {
    showDrawer(!!history.state?.drawer && compact.matches);
    if (here() === shown) {
      selectDay();
      return;
    }
    const grid = document.querySelector(".cal-grid[data-start]");
    const params = new URLSearchParams(location.search);
    // Without `vue`, the agenda opens in the last view used: this one.
    if (grid && location.pathname === "/agenda" && (params.get("vue") ?? grid.dataset.view) === grid.dataset.view) {
      const day = params.get("depuis");
      const start = day && !Number.isNaN(Date.parse(day)) ? mondayOf(day) : grid.dataset.today;
      showWeeks(start, location.href, false);
    } else {
      schedule(0);
    }
  });

  // On a phone, the agenda fills the screen and a swipe up or down moves the weeks, following the finger.
  // The weeks already fetched on either side come along with the strip.
  let swipe = null;
  let swipedAt = 0;
  const SWIPE_MIN = 8;

  const beginSwipe = () => {
    const strip = startSlide();
    const current = heading ?? strip.dataset.start;
    let base = holdStrip();
    for (const weeks of [-stepWeeks(), stepWeeks()]) {
      const entry = pages.get(weeksUrl(addDays(current, weeks * 7), strip));
      if (entry?.loaded) base = addWeeks(entry.loaded);
    }
    return { current, base, lowest: strip.parentElement.offsetHeight - strip.offsetHeight };
  };

  const dragTo = (dy) => {
    let y = swipe.base + dy;
    // Past the weeks loaded, it resists.
    if (y > 0) y *= 0.3;
    else if (y < swipe.lowest) y = swipe.lowest + (y - swipe.lowest) * 0.3;
    slide.strip.style.transform = `translateY(${y}px)`;
  };

  const endSwipe = (dy, speed) => {
    const later = dy < -60 || (speed < -0.4 && dy < -20);
    const earlier = dy > 60 || (speed > 0.4 && dy > 20);
    if (later || earlier) {
      moveWeeks(later ? stepWeeks() : -stepWeeks());
      return;
    }
    // Not far enough: back to where it was.
    const strip = slide.strip;
    const animation = glide(offsetOf(strip), -weekRow(strip, swipe.current).offsetTop, 250);
    const current = swipe.current;
    animation.finished.then(
      () => {
        if (slide?.animation !== animation) return;
        const page = pages.get(weeksUrl(current, strip))?.loaded;
        if (page) {
          slide = null;
          heading = null;
          land(page);
        } else if (heading === null) {
          // Nothing was moving: the strip goes back to being the grid.
          slide = null;
          // The weeks on screen, without the ones brought along.
          const keep = new Set();
          for (let week = 0; week < Number(strip.dataset.span); week++) {
            const row = weekRow(strip, addDays(current, week * 7));
            if (row) rowCells(row).forEach((cell) => keep.add(cell));
          }
          for (const cell of [...strip.children]) if (!keep.has(cell)) cell.remove();
          strip.getAnimations().forEach((running) => running.cancel());
          strip.style.transform = "";
          strip.parentElement.replaceWith(strip);
          selectDay();
        }
        // Otherwise, the weeks it was heading to are still on their way: they land when they arrive.
        if (!slide && wanted && !inUse()) schedule();
      },
      () => {},
    );
  };

  document.addEventListener(
    "touchstart",
    (event) => {
      swipe = null;
      if (!compact.matches || event.touches.length !== 1 || !event.target.closest(".cal-body")) return;
      const touch = event.touches[0];
      swipe = { x: touch.clientX, y: touch.clientY, at: event.timeStamp, dragging: false, last: [touch.clientY, event.timeStamp] };
    },
    { passive: true },
  );
  document.addEventListener(
    "touchmove",
    (event) => {
      if (!swipe || event.touches.length !== 1) return;
      const touch = event.touches[0];
      const dx = touch.clientX - swipe.x;
      const dy = touch.clientY - swipe.y;
      if (!swipe.dragging) {
        if (Math.abs(dx) > SWIPE_MIN && Math.abs(dx) > Math.abs(dy)) {
          swipe = null;
          return;
        }
        if (Math.abs(dy) < SWIPE_MIN) return;
        Object.assign(swipe, { dragging: true }, beginSwipe());
      }
      event.preventDefault();
      swipe.previous = swipe.last;
      swipe.last = [touch.clientY, event.timeStamp];
      dragTo(dy);
    },
    { passive: false },
  );
  const finishTouch = (event) => {
    if (!swipe?.dragging) {
      swipe = null;
      return;
    }
    const [y, at] = swipe.last;
    const [y0, at0] = swipe.previous || [swipe.y, swipe.at];
    const speed = at > at0 ? (y - y0) / (at - at0) : 0;
    swipedAt = event.timeStamp;
    endSwipe(y - swipe.y, event.type === "touchcancel" ? 0 : speed);
    swipe = null;
  };
  document.addEventListener("touchend", finishTouch);
  document.addEventListener("touchcancel", finishTouch);
  // A swipe is not a tap on the day it started on.
  document.addEventListener(
    "click",
    (event) => {
      if (event.timeStamp - swipedAt < 400 && event.target.closest(".cal-body")) {
        event.preventDefault();
        event.stopImmediatePropagation();
      }
    },
    true,
  );

  // The drawer follows a finger pulling it down from its top, and closes when let go far enough.
  let pull = null;
  document.addEventListener(
    "touchstart",
    (event) => {
      pull = null;
      const panel = event.target.closest(".day-panel");
      if (!panel || !drawerShown() || !compact.matches || event.touches.length !== 1) return;
      pull = { panel, y: event.touches[0].clientY, at: event.timeStamp, dy: 0, pulling: false };
    },
    { passive: true },
  );
  document.addEventListener(
    "touchmove",
    (event) => {
      if (!pull) return;
      const dy = event.touches[0].clientY - pull.y;
      if (!pull.pulling) {
        // Only down, and only once its content is scrolled to the top.
        if (dy < SWIPE_MIN || pull.panel.scrollTop > 0) {
          if (dy < -SWIPE_MIN) pull = null;
          return;
        }
        pull.pulling = true;
        pull.panel.classList.add("pulled");
      }
      event.preventDefault();
      pull.dy = Math.max(0, dy);
      pull.panel.style.transform = `translateY(${pull.dy}px)`;
    },
    { passive: false },
  );
  const letGo = (event) => {
    if (!pull?.pulling) {
      pull = null;
      return;
    }
    const { panel, dy, at } = pull;
    pull = null;
    panel.classList.remove("pulled");
    panel.style.transform = "";
    if (dy > Math.min(120, panel.offsetHeight / 3) || dy / Math.max(1, event.timeStamp - at) > 0.6) closeDrawer();
  };
  document.addEventListener("touchend", letGo);
  document.addEventListener("touchcancel", letGo);

  document.addEventListener("focusout", () => wanted && schedule());
  document.addEventListener("pause", () => wanted && schedule(), true);
  document.addEventListener("ended", () => wanted && schedule(), true);
  document.addEventListener("visibilitychange", () => document.visibilityState === "visible" && schedule());

  // The user's own changes: the server answers with this event.
  document.addEventListener("koun:changed", () => {
    pages.clear();
    schedule(0);
  });
  document.addEventListener("htmx:afterRequest", (event) => {
    const form = event.detail.elt;
    if (event.detail.successful && form instanceof HTMLFormElement) form.reset();
  });

  // Everybody else's: the worker, the reviewer, the agents, the app. Over http, a browser opens at most
  // six connections to a server, and a stream holds one: only the page on screen keeps it open. Pages
  // left behind (kept for the back button) or in hidden tabs would otherwise block every other request.
  let source = null;
  const listen = () => {
    if (source || !("EventSource" in window) || document.visibilityState !== "visible") return;
    source = new EventSource("/api/events");
    let connected = false;
    // On a reconnection, changes may have been missed.
    source.addEventListener("open", () => {
      if (connected) schedule();
      connected = true;
    });
    for (const name of ["capture", "item", "review", "resync"]) {
      source.addEventListener(name, () => {
        pages.clear();
        schedule();
      });
    }
  };
  const stopListening = () => {
    source?.close();
    source = null;
  };
  addEventListener("pagehide", stopListening);
  addEventListener("pageshow", (event) => {
    listen();
    // Back from the back/forward cache: it may be out of date.
    if (event.persisted) schedule(0);
  });
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "visible") {
      listen();
    } else {
      stopListening();
    }
  });

  // Errors of the forms, shown for a few seconds.
  const toast = (message) => {
    const box = document.createElement("div");
    box.className = "toast";
    box.setAttribute("role", "alert");
    box.textContent = message;
    document.body.append(box);
    setTimeout(() => box.remove(), 6000);
  };
  // The server's messages are in English, for the API: these are for the user.
  document.addEventListener("htmx:responseError", (event) => {
    const status = event.detail.xhr.status;
    if (status === 409) {
      // Usually the page is behind: already answered, or locked.
      toast("Ce n'est plus possible : la page n'était pas à jour.");
      schedule(0);
    } else if (status === 404) {
      toast("Introuvable : il a peut-être été supprimé.");
      schedule(0);
    } else {
      toast("Le serveur a renvoyé une erreur (" + status + ").");
    }
  });
  document.addEventListener("htmx:sendError", () => toast("Le serveur ne répond pas."));

  setUp(document);
})();
