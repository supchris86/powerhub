// PowerHub for Pebble — your jump starter's battery and clamp status on your wrist.
//
// The watch can't reach the jump starter itself, so it asks the PowerHub Android app
// (through the Pebble phone app, classic PebbleKit) and draws what comes back.
// Keys match watch/package.json and android/.../Pebble.kt.

#include <pebble.h>

enum { ST_SEARCHING, ST_LIVE, ST_LAST, ST_NOT_FOUND, ST_BT_OFF, ST_NO_STARTER, ST_NO_PERMISSION };
enum { CL_UNKNOWN = -3, CL_UNPLUGGED = -2, CL_OFF = 0, CL_READY, CL_REVERSED, CL_SHORT, CL_LOW, CL_CHARGE_BACK, CL_HOT };
enum { IC_OK, IC_WARN, IC_PLUG, IC_CLAMP, IC_BOLT, IC_SEARCH, IC_PHONE };

#define PERSIST_DATA 1
#define DATA_VERSION 1

typedef struct {
  uint8_t version;
  int8_t state;
  int8_t battery;   // -1 unknown
  int8_t clamps;
  int16_t temp;     // -999 unknown
  int8_t unit;      // 0 °F, 1 °C
  int8_t danger;
  int16_t age;      // minutes old when received
  time_t received;
  char name[24];
} Data;

static Data s;
static Window *s_win;
static Layer *s_canvas;
static AppTimer *s_ping, *s_timeout, *s_tick;
static bool s_heard;      // a reply arrived since launch
static bool s_no_phone;   // asked and nobody answered
static int s_dots;

// ─────────────────────────── helpers ───────────────────────────

static bool is_big(GRect b) { return b.size.w >= 200; }

static GColor level_color(int pct) {
#ifdef PBL_COLOR
  if (pct >= 60) return GColorIslamicGreen;
  if (pct >= 30) return GColorChromeYellow;
  return GColorRed;
#else
  (void)pct;
  return GColorBlack;
#endif
}

static int minutes_old(void) {
  if (s.received == 0) return 0;
  return s.age + (int)((time(NULL) - s.received) / 60);
}

static void age_text(char *buf, size_t n, int m) {
  if (m < 1) snprintf(buf, n, "now");
  else if (m < 60) snprintf(buf, n, "%dm ago", m);
  else if (m < 48 * 60) snprintf(buf, n, "%dh ago", m / 60);
  else snprintf(buf, n, "%dd ago", m / 1440);
}

static const char *clamp_title(void) {
  switch (s.clamps) {
    case CL_UNKNOWN: return s.state == ST_SEARCHING ? "Connecting" : "Out of range";
    case CL_UNPLUGGED: return "Cable unplugged";
    case CL_OFF: return "Clamps off battery";
    case CL_READY: return "Ready to jump";
    case CL_REVERSED: return "Reversed! Swap clamps";
    case CL_SHORT: return "Short circuit!";
    case CL_LOW: return "Low battery! Recharge";
    case CL_CHARGE_BACK: return "Charging back";
    case CL_HOT: return "Too hot! Let it cool";
    default: return "Unknown";
  }
}

static int clamp_icon(void) {
  if (s.danger) return IC_WARN;
  switch (s.clamps) {
    case CL_READY: return IC_OK;
    case CL_UNPLUGGED: return IC_PLUG;
    case CL_OFF: return IC_CLAMP;
    case CL_CHARGE_BACK: return IC_BOLT;
    case CL_UNKNOWN: return IC_SEARCH;
    default: return IC_WARN;
  }
}

// ─────────────────────────── drawing ───────────────────────────

static const GPathInfo BOLT = { 6, (GPoint[]) { {3, -10}, {-6, 2}, {-1, 2}, {-3, 10}, {6, -2}, {1, -2} } };

static void draw_bolt(GContext *ctx, GPoint c, GColor col) {
  GPath *p = gpath_create(&BOLT);
  gpath_move_to(p, c);
  graphics_context_set_fill_color(ctx, col);
  gpath_draw_filled(ctx, p);
  gpath_destroy(p);
}

// A hand-drawn style battery: thick rounded outline, nub, and a fill for the level.
static void draw_battery(GContext *ctx, GRect r, int pct, GColor ink, GColor fill) {
  int nub = r.size.h / 3;
  GRect body = GRect(r.origin.x, r.origin.y, r.size.w - 6, r.size.h);
  graphics_context_set_fill_color(ctx, ink);
  graphics_fill_rect(ctx, GRect(body.origin.x + body.size.w, r.origin.y + (r.size.h - nub) / 2, 6, nub), 2, GCornersRight);
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 3);
  graphics_draw_round_rect(ctx, body, 6);
  if (pct > 0) {
    GRect in = grect_inset(body, GEdgeInsets(5));
    int w = in.size.w * (pct > 100 ? 100 : pct) / 100;
    if (w < 3) w = 3;
    graphics_context_set_fill_color(ctx, fill);
    graphics_fill_rect(ctx, GRect(in.origin.x, in.origin.y, w, in.size.h), 3, GCornersAll);
  }
}

static void draw_icon(GContext *ctx, GPoint c, int kind, GColor ink, GColor accent) {
  graphics_context_set_stroke_width(ctx, 3);
  graphics_context_set_stroke_color(ctx, accent);
  graphics_context_set_fill_color(ctx, accent);
  switch (kind) {
    case IC_OK:
      graphics_draw_circle(ctx, c, 11);
      graphics_draw_line(ctx, GPoint(c.x - 5, c.y), GPoint(c.x - 1, c.y + 4));
      graphics_draw_line(ctx, GPoint(c.x - 1, c.y + 4), GPoint(c.x + 6, c.y - 4));
      break;
    case IC_WARN: {
      GPoint a = GPoint(c.x, c.y - 11), b = GPoint(c.x - 12, c.y + 10), d = GPoint(c.x + 12, c.y + 10);
      graphics_draw_line(ctx, a, b); graphics_draw_line(ctx, b, d); graphics_draw_line(ctx, d, a);
      graphics_draw_line(ctx, GPoint(c.x, c.y - 4), GPoint(c.x, c.y + 2));
      graphics_fill_circle(ctx, GPoint(c.x, c.y + 6), 1);
      break;
    }
    case IC_PLUG:
      graphics_context_set_stroke_color(ctx, ink);
      graphics_draw_round_rect(ctx, GRect(c.x - 7, c.y - 4, 14, 10), 3);
      graphics_draw_line(ctx, GPoint(c.x - 3, c.y - 10), GPoint(c.x - 3, c.y - 5));
      graphics_draw_line(ctx, GPoint(c.x + 3, c.y - 10), GPoint(c.x + 3, c.y - 5));
      graphics_draw_line(ctx, GPoint(c.x, c.y + 7), GPoint(c.x, c.y + 11));
      break;
    case IC_CLAMP:
#ifdef PBL_COLOR
      graphics_context_set_stroke_color(ctx, GColorRed);
#endif
      graphics_draw_circle(ctx, GPoint(c.x - 6, c.y), 5);
      graphics_draw_line(ctx, GPoint(c.x - 8, c.y), GPoint(c.x - 4, c.y));
      graphics_draw_line(ctx, GPoint(c.x - 6, c.y - 2), GPoint(c.x - 6, c.y + 2));
      graphics_context_set_stroke_color(ctx, ink);
      graphics_draw_circle(ctx, GPoint(c.x + 7, c.y), 5);
      graphics_draw_line(ctx, GPoint(c.x + 5, c.y), GPoint(c.x + 9, c.y));
      break;
    case IC_BOLT:
      draw_bolt(ctx, c, accent);
      break;
    case IC_SEARCH:
      for (int i = 0; i < 3; i++) {
        bool on = (s_dots % 3) == i;
        graphics_context_set_fill_color(ctx, on ? accent : ink);
        graphics_fill_circle(ctx, GPoint(c.x - 8 + i * 8, c.y), on ? 3 : 2);
      }
      break;
    case IC_PHONE:
      graphics_context_set_stroke_color(ctx, ink);
      graphics_draw_round_rect(ctx, GRect(c.x - 7, c.y - 12, 14, 24), 3);
      graphics_draw_line(ctx, GPoint(c.x - 2, c.y + 8), GPoint(c.x + 2, c.y + 8));
      break;
  }
}

// Full-screen message when there's no reading to show.
static void draw_message(GContext *ctx, GRect b, int icon, const char *title, const char *body, GColor ink, GColor accent) {
  bool big = is_big(b);
  int inset = PBL_IF_ROUND_ELSE(b.size.w / 8, 8);
  GRect col = GRect(inset, 0, b.size.w - 2 * inset, b.size.h);
  int y = b.size.h / 2 - (big ? 62 : 52);
  draw_icon(ctx, GPoint(b.size.w / 2, y + 14), icon, ink, accent);
  y += 34;
  graphics_context_set_text_color(ctx, ink);
  GFont tf = fonts_get_system_font(big ? FONT_KEY_GOTHIC_24_BOLD : FONT_KEY_GOTHIC_18_BOLD);
  graphics_draw_text(ctx, title, tf, GRect(col.origin.x, y, col.size.w, 52), GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
  GSize ts = graphics_text_layout_get_content_size(title, tf, GRect(0, 0, col.size.w, 52), GTextOverflowModeWordWrap, GTextAlignmentCenter);
  y += ts.h + 4;
  graphics_draw_text(ctx, body, fonts_get_system_font(big ? FONT_KEY_GOTHIC_18 : FONT_KEY_GOTHIC_14),
                     GRect(col.origin.x, y, col.size.w, b.size.h - y - 4), GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
}

static void canvas_update(Layer *layer, GContext *ctx) {
  GRect b = layer_get_bounds(layer);
  bool big = is_big(b);
  bool danger = s.danger && s.state == ST_LIVE;
  GColor bg = danger ? COLOR_FALLBACK(GColorRed, GColorBlack) : GColorWhite;
  GColor ink = danger ? GColorWhite : GColorBlack;
  GColor accent = danger ? GColorWhite : COLOR_FALLBACK(GColorOrange, GColorBlack);
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_rect(ctx, b, 0, GCornerNone);
  graphics_context_set_antialiased(ctx, true);

  // Nothing to show yet: explain why.
  if (!s_heard && s_no_phone && s.battery < 0) {
    draw_message(ctx, b, IC_PHONE, "No answer from phone", "Open PowerHub on your phone and turn on Watch link.", ink, accent);
    return;
  }
  if (s.state == ST_NO_STARTER) { draw_message(ctx, b, IC_PHONE, "No jump starter yet", "Add yours in PowerHub on your phone.", ink, accent); return; }
  if (s.state == ST_NO_PERMISSION) { draw_message(ctx, b, IC_PHONE, "Bluetooth not allowed", "Open PowerHub on your phone and allow Bluetooth.", ink, accent); return; }
  if (s.battery < 0) {
    if (s.state == ST_BT_OFF) draw_message(ctx, b, IC_PHONE, "Bluetooth is off", "Turn on Bluetooth on your phone.", ink, accent);
    else if (s.state == ST_NOT_FOUND) draw_message(ctx, b, IC_SEARCH, "Out of range", "Turn the jump starter on and bring it near your phone.", ink, accent);
    else draw_message(ctx, b, IC_SEARCH, "Looking for your jump starter", "", ink, accent);
    return;
  }

  int w = b.size.w, h = b.size.h;
  int side = PBL_IF_ROUND_ELSE(w / 6, big ? 12 : 8);
  (void)side;
  GFont small = fonts_get_system_font(big ? FONT_KEY_GOTHIC_18_BOLD : FONT_KEY_GOTHIC_14_BOLD);
  GFont title = fonts_get_system_font(big ? FONT_KEY_GOTHIC_24_BOLD : FONT_KEY_GOTHIC_18_BOLD);
  GFont huge = fonts_get_system_font(FONT_KEY_BITHAM_42_BOLD);
  graphics_context_set_text_color(ctx, ink);

  // Top line: name (left) and how fresh the reading is (right). On round, both centred, stacked.
  char fresh[28];
  if (s.state == ST_LIVE) snprintf(fresh, sizeof fresh, "Live");
  else if (s.state == ST_SEARCHING) snprintf(fresh, sizeof fresh, "Looking%s", s_dots % 3 == 0 ? "." : s_dots % 3 == 1 ? ".." : "...");
  else age_text(fresh, sizeof fresh, minutes_old());
  int top = PBL_IF_ROUND_ELSE(h / 9, 2);
#ifdef PBL_ROUND
  if (!big && s.temp > -999 && s.state == ST_LIVE) {
    size_t n = strlen(fresh);
    snprintf(fresh + n, sizeof fresh - n, " · %d°%s", s.temp, s.unit ? "C" : "F");
  }
  graphics_draw_text(ctx, fresh, small, GRect(0, top, w, 20), GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  top += big ? 22 : 16;
#else
  draw_bolt(ctx, GPoint(side + 4, top + 10), accent);
  graphics_draw_text(ctx, s.name, small, GRect(side + 12, top, w - side * 2 - 62, 20), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  if (s.state == ST_LIVE) {
    graphics_context_set_fill_color(ctx, danger ? GColorWhite : COLOR_FALLBACK(GColorIslamicGreen, GColorBlack));
    graphics_fill_circle(ctx, GPoint(w - side - 30, top + 10), 3);
  }
  graphics_draw_text(ctx, fresh, small, GRect(w - side - 56, top, 56, 20), GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
  top += big ? 24 : 18;
#endif

  // Big percentage, then the battery drawing.
  char pct[8];
  snprintf(pct, sizeof pct, "%d%%", s.battery);
  int pct_y = top + PBL_IF_ROUND_ELSE(-2, big ? 6 : 0);
  graphics_draw_text(ctx, pct, huge, GRect(0, pct_y, w, 50), GTextOverflowModeFill, GTextAlignmentCenter, NULL);
  int bat_w = PBL_IF_ROUND_ELSE(w * 52 / 100, w - side * 2 - (big ? 20 : 8));
  int bat_h = big ? 34 : 26;
  int bat_y = pct_y + 50;
  GColor fill = danger ? GColorWhite : level_color(s.battery);
  draw_battery(ctx, GRect((w - bat_w) / 2, bat_y, bat_w, bat_h), s.battery, ink, fill);

  // Clamp status: icon + words.
  int cy = bat_y + bat_h + (big ? 14 : 8);
  const char *ct = clamp_title();
  GColor icol = danger ? GColorWhite
              : s.clamps == CL_READY ? COLOR_FALLBACK(GColorIslamicGreen, GColorBlack)
              : COLOR_FALLBACK(GColorOrange, GColorBlack);
#ifdef PBL_ROUND
  if (big) {
    draw_icon(ctx, GPoint(w / 2, cy + 12), clamp_icon(), ink, icol);
    graphics_draw_text(ctx, ct, title, GRect(w / 8, cy + 26, w * 3 / 4, 50), GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
  } else {
    // Time Round is tight: words only, two lines at most, between the battery and the bezel.
    graphics_draw_text(ctx, ct, title, GRect(w / 6, cy - 4, w * 2 / 3, 44), GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
#else
  draw_icon(ctx, GPoint(side + 13, cy + 14), clamp_icon(), ink, icol);
  graphics_draw_text(ctx, ct, title, GRect(side + 32, cy - 2, w - side * 2 - 32, 50), GTextOverflowModeWordWrap, GTextAlignmentLeft, NULL);
#endif

  // Bottom line: temperature and a hint that DOWN shows the steps.
#ifndef PBL_ROUND
  int by = h - (big ? 24 : 18);
  if (s.temp > -999 && s.state == ST_LIVE) {
    char t[12];
    snprintf(t, sizeof t, "%d°%s", s.temp, s.unit ? "C" : "F");
    graphics_draw_text(ctx, t, small, GRect(side, by, 60, 20), GTextOverflowModeFill, GTextAlignmentLeft, NULL);
  }
  graphics_draw_text(ctx, "How to", small, GRect(w - side - 80, by, 68, 20), GTextOverflowModeFill, GTextAlignmentRight, NULL);
  int ty = by + (big ? 11 : 9);
  graphics_context_set_fill_color(ctx, ink);
  GPathInfo tri = { 3, (GPoint[]) { {w - side - 9, ty - 3}, {w - side - 1, ty - 3}, {w - side - 5, ty + 2} } };
  GPath *tp = gpath_create(&tri);
  gpath_draw_filled(ctx, tp);
  gpath_destroy(tp);
#else
  if (big && s.temp > -999 && s.state == ST_LIVE) {
    char t[12];
    snprintf(t, sizeof t, "%d°%s", s.temp, s.unit ? "C" : "F");
    graphics_draw_text(ctx, t, small, GRect(0, h - h / 7 - 8, w, 20), GTextOverflowModeFill, GTextAlignmentCenter, NULL);
  }
#endif
}

// ─────────────────────────── steps window ───────────────────────────

static const char STEPS[] =
  "How to jump-start\n\n"
  "1. Vehicle off, lights and accessories off.\n\n"
  "2. Plug the clamp cable into the jump starter.\n\n"
  "3. Red clamp to battery + .\n\n"
  "4. Black clamp to battery − or bare metal on the engine.\n\n"
  "5. Wait for \"Ready to jump\".\n\n"
  "6. Start the vehicle. If it doesn't start, wait a minute before trying again.\n\n"
  "7. Once running: black off, red off, unplug the cable.\n\n"
  "Follow the safety instructions that came with your jump starter.";

static ScrollLayer *s_scroll;
static TextLayer *s_steps_text;

static void steps_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  GRect b = layer_get_bounds(root);
  s_scroll = scroll_layer_create(b);
  scroll_layer_set_click_config_onto_window(s_scroll, w);
  int pad = PBL_IF_ROUND_ELSE(b.size.w / 8, 6);
  s_steps_text = text_layer_create(GRect(pad, 4, b.size.w - 2 * pad, 2000));
  text_layer_set_text(s_steps_text, STEPS);
  text_layer_set_font(s_steps_text, fonts_get_system_font(is_big(b) ? FONT_KEY_GOTHIC_24_BOLD : FONT_KEY_GOTHIC_18_BOLD));
  text_layer_set_text_alignment(s_steps_text, PBL_IF_ROUND_ELSE(GTextAlignmentCenter, GTextAlignmentLeft));
  GSize sz = text_layer_get_content_size(s_steps_text);
  text_layer_set_size(s_steps_text, GSize(b.size.w - 2 * pad, sz.h + 8));
  scroll_layer_add_child(s_scroll, text_layer_get_layer(s_steps_text));
  scroll_layer_set_content_size(s_scroll, GSize(b.size.w, sz.h + 24));
  layer_add_child(root, scroll_layer_get_layer(s_scroll));
#ifdef PBL_ROUND
  text_layer_enable_screen_text_flow_and_paging(s_steps_text, 4);
  scroll_layer_set_paging(s_scroll, true);
#endif
}

static void steps_unload(Window *w) {
  text_layer_destroy(s_steps_text);
  scroll_layer_destroy(s_scroll);
  window_destroy(w);
}

static void show_steps(void) {
  Window *w = window_create();
  window_set_window_handlers(w, (WindowHandlers) { .load = steps_load, .unload = steps_unload });
  window_stack_push(w, true);
}

// ─────────────────────────── phone link ───────────────────────────

static void redraw(void) { if (s_canvas) layer_mark_dirty(s_canvas); }

#ifndef POWERHUB_DEMO
static void timeout_cb(void *ctx) {
  s_timeout = NULL;
  if (!s_heard) { s_no_phone = true; redraw(); }
}

static void send_cmd(int cmd) {
  DictionaryIterator *it;
  if (app_message_outbox_begin(&it) != APP_MSG_OK) return;
  dict_write_int32(it, MESSAGE_KEY_CMD, cmd);
  app_message_outbox_send();
}

static void ask(void) {
  send_cmd(1);
  if (!s_heard && !s_timeout) s_timeout = app_timer_register(8000, timeout_cb, NULL);
}

static void ping_cb(void *ctx) {
  ask();
  s_ping = app_timer_register(30000, ping_cb, NULL);
}

static int32_t get_int(DictionaryIterator *it, uint32_t key, int32_t def) {
  Tuple *t = dict_find(it, key);
  return t ? t->value->int32 : def;
}

static void inbox(DictionaryIterator *it, void *ctx) {
  bool was_danger = s.danger && s.state == ST_LIVE;
  s.state = get_int(it, MESSAGE_KEY_STATE, s.state);
  s.battery = get_int(it, MESSAGE_KEY_BATTERY, s.battery);
  s.clamps = get_int(it, MESSAGE_KEY_CLAMPS, CL_UNKNOWN);
  s.temp = get_int(it, MESSAGE_KEY_TEMP, -999);
  s.unit = get_int(it, MESSAGE_KEY_UNIT, s.unit);
  s.age = get_int(it, MESSAGE_KEY_AGE, 0);
  s.danger = get_int(it, MESSAGE_KEY_DANGER, 0);
  Tuple *n = dict_find(it, MESSAGE_KEY_NAME);
  if (n) strncpy(s.name, n->value->cstring, sizeof s.name - 1);
  s.received = time(NULL);
  s_heard = true;
  s_no_phone = false;
  if (s_timeout) { app_timer_cancel(s_timeout); s_timeout = NULL; }
  bool danger = s.danger && s.state == ST_LIVE;
  if (danger && !was_danger) {
    static const uint32_t pat[] = { 400, 150, 400, 150, 400 };
    vibes_enqueue_custom_pattern((VibePattern) { .durations = pat, .num_segments = 5 });
  }
  persist_write_data(PERSIST_DATA, &s, sizeof s);
  redraw();
}
#endif

// ─────────────────────────── demo (screenshots) ───────────────────────────

#ifdef POWERHUB_DEMO
static int s_demo;
static void demo_cb(void *ctx) {
  static const struct { int8_t state, battery, clamps, danger; int16_t temp, age; } D[] = {
    { ST_LIVE, 87, CL_READY, 0, 72, 0 },
    { ST_LIVE, 64, CL_UNPLUGGED, 0, 70, 0 },
    { ST_LIVE, 55, CL_REVERSED, 1, 75, 0 },
    { ST_LAST, 24, CL_UNKNOWN, 0, -999, 190 },
    { ST_NOT_FOUND, -1, CL_UNKNOWN, 0, -999, 0 },
  };
  int i = s_demo++ % 5;
  s.state = D[i].state; s.battery = D[i].battery; s.clamps = D[i].clamps; s.danger = D[i].danger;
  s.temp = D[i].temp; s.age = D[i].age; s.received = time(NULL); s.unit = 0;
  strcpy(s.name, "Duracell 1100");
  s_heard = true;
  redraw();
  app_timer_register(8000, demo_cb, NULL);
}
#endif

// ─────────────────────────── main window ───────────────────────────

static void tick_cb(void *ctx) {
  s_dots++;
  if (s.state == ST_SEARCHING || s.battery < 0 || s.state != ST_LIVE) redraw();
  s_tick = app_timer_register(s.state == ST_SEARCHING || s.battery < 0 ? 500 : 30000, tick_cb, NULL);
}

static void select_click(ClickRecognizerRef r, void *ctx) {
#ifndef POWERHUB_DEMO
  s_no_phone = false;
  s_heard = false;
  if (s.state == ST_LIVE) s.state = ST_SEARCHING;
  ask();
  vibes_short_pulse();
  redraw();
#endif
}

static void down_click(ClickRecognizerRef r, void *ctx) { show_steps(); }

static void click_config(void *ctx) {
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
  window_single_click_subscribe(BUTTON_ID_DOWN, down_click);
  window_single_click_subscribe(BUTTON_ID_UP, select_click);
}

static void win_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_canvas = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_canvas, canvas_update);
  layer_add_child(root, s_canvas);
}

static void win_unload(Window *w) { layer_destroy(s_canvas); s_canvas = NULL; }

static void init(void) {
  memset(&s, 0, sizeof s);
  s.battery = -1; s.clamps = CL_UNKNOWN; s.temp = -999; s.state = ST_SEARCHING;
  strcpy(s.name, "PowerHub");
  Data saved;
  if (persist_read_data(PERSIST_DATA, &saved, sizeof saved) == (int)sizeof saved && saved.version == DATA_VERSION) {
    s = saved;
    // An old reading is a last-known one until the phone says otherwise.
    if (s.battery >= 0) { s.state = ST_LAST; s.danger = 0; s.clamps = CL_UNKNOWN; }
  }
  s.version = DATA_VERSION;

  s_win = window_create();
  window_set_click_config_provider(s_win, click_config);
  window_set_window_handlers(s_win, (WindowHandlers) { .load = win_load, .unload = win_unload });
  window_stack_push(s_win, true);

#ifdef POWERHUB_DEMO
  demo_cb(NULL);
#else
  app_message_register_inbox_received(inbox);
  app_message_open(256, 64);
  ping_cb(NULL);
#endif
  s_tick = app_timer_register(500, tick_cb, NULL);
}

static void deinit(void) {
#ifndef POWERHUB_DEMO
  send_cmd(2);
#endif
  window_destroy(s_win);
}

int main(void) {
  init();
  app_event_loop();
  deinit();
}
