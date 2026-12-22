// SPDX-License-Identifier: GPL-3.0-or-later
// EMBER Air: the Flipper's Sub-GHz receiver for the EMBER R1 (Netrunner, «Эфир»). Receive only — this app
// never transmits. Started over Bluetooth RPC with args "RPC <ptr>", it sends what it hears as
// tab-separated UTF-8 lines through RPC data exchange:
//   hello <freq> <preset>    after start and every change
//   r <rssi×10>              the level, twice a second
//   s <freq> <rssi×10> <text> a decoded signal (the decoder's own description, lines joined by \n)
// and takes commands the same way: "f <hz>" — listen there, "p 0|1" — AM 650 / FM 476.
// It works on its own too (from the Flipper's menu): ←→ change the frequency, Back exits.

#include <furi.h>
#include <furi_hal.h>
#include <gui/gui.h>
#include <notification/notification_messages.h>
#include <rpc/rpc_app.h>
#include <lib/subghz/receiver.h>
#include <lib/subghz/subghz_worker.h>
#include <lib/subghz/subghz_protocol_registry.h>
#include <lib/subghz/devices/devices.h>
#include <lib/subghz/devices/cc1101_int/cc1101_int_interconnect.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>

#define TEXT_MAX 240

typedef enum { EvSignal, EvTick, EvData, EvExit, EvKey } EvType;

// Small on purpose: events are made on other threads' stacks (the radio worker, RPC, the timer, the GUI),
// so text travels on the heap (the main loop frees it).
typedef struct {
    EvType type;
    InputEvent input;
    char* text;
} Ev;

static char* copy_text(const char* src, size_t n) {
    if(n > TEXT_MAX - 1) n = TEXT_MAX - 1;
    char* t = malloc(n + 1);
    memcpy(t, src, n);
    t[n] = 0;
    return t;
}

static const uint32_t FREQS[] = {
    300000000, 315000000, 318000000, 390000000, 418000000, 433075000,
    433920000, 434420000, 868350000, 915000000};
#define FREQ_N (sizeof(FREQS) / sizeof(FREQS[0]))

typedef struct {
    FuriMessageQueue* q;
    Gui* gui;
    ViewPort* vp;
    FuriTimer* timer;
    FuriMutex* m;
    RpcAppSystem* rpc;
    const SubGhzDevice* dev;
    SubGhzEnvironment* env;
    SubGhzReceiver* rx;
    SubGhzWorker* worker;
    uint32_t freq;
    uint8_t preset; // 0 AM650, 1 FM476
    float rssi;
    uint32_t count;
    char last[48];
    uint8_t ticks;
} App;

static FuriHalSubGhzPreset preset_of(uint8_t p) {
    return p == 1 ? FuriHalSubGhzPreset2FSKDev476Async : FuriHalSubGhzPresetOok650Async;
}

static void send(App* app, const char* s) {
    if(app->rpc) rpc_system_app_exchange_data(app->rpc, (const uint8_t*)s, strlen(s));
}

static void rx_stop(App* app) {
    if(subghz_worker_is_running(app->worker)) {
        subghz_worker_stop(app->worker);
        subghz_devices_stop_async_rx(app->dev);
    }
    subghz_devices_idle(app->dev);
}

static void rx_start(App* app) {
    rx_stop(app);
    subghz_receiver_reset(app->rx);
    subghz_devices_load_preset(app->dev, preset_of(app->preset), NULL);
    app->freq = subghz_devices_set_frequency(app->dev, app->freq);
    subghz_devices_flush_rx(app->dev);
    subghz_devices_set_rx(app->dev);
    subghz_devices_start_async_rx(app->dev, subghz_worker_rx_callback, app->worker);
    subghz_worker_start(app->worker);
    char s[48];
    snprintf(s, sizeof(s), "hello\t%lu\t%u", (unsigned long)app->freq, app->preset);
    send(app, s);
}

static void on_decode(SubGhzReceiver* receiver, SubGhzProtocolDecoderBase* base, void* ctx) {
    App* app = ctx;
    FuriString* str = furi_string_alloc();
    subghz_protocol_decoder_base_get_string(base, str);
    Ev ev = {.type = EvSignal, .text = copy_text(furi_string_get_cstr(str), furi_string_size(str))};
    furi_string_free(str);
    if(furi_message_queue_put(app->q, &ev, 0) != FuriStatusOk) free(ev.text);
    subghz_receiver_reset(receiver);
}

static void on_rpc(const RpcAppSystemEvent* event, void* ctx) {
    App* app = ctx;
    Ev ev = {.type = EvExit};
    switch(event->type) {
    case RpcAppEventTypeSessionClose:
        rpc_system_app_set_callback(app->rpc, NULL, NULL);
        app->rpc = NULL;
        furi_message_queue_put(app->q, &ev, furi_ms_to_ticks(500));
        break;
    case RpcAppEventTypeAppExit:
        rpc_system_app_confirm(app->rpc, true);
        furi_message_queue_put(app->q, &ev, furi_ms_to_ticks(500));
        break;
    case RpcAppEventTypeDataExchange: {
        ev.type = EvData;
        ev.text = copy_text((const char*)event->data.bytes.ptr, event->data.bytes.size);
        if(furi_message_queue_put(app->q, &ev, furi_ms_to_ticks(500)) != FuriStatusOk) free(ev.text);
        rpc_system_app_confirm(app->rpc, true);
        break;
    }
    default:
        rpc_system_app_confirm(app->rpc, false);
        break;
    }
}

static void on_input(InputEvent* input, void* ctx) {
    App* app = ctx;
    Ev ev = {.type = EvKey, .input = *input};
    furi_message_queue_put(app->q, &ev, 0);
}

static void on_tick(void* ctx) {
    App* app = ctx;
    Ev ev = {.type = EvTick};
    furi_message_queue_put(app->q, &ev, 0);
}

static void on_draw(Canvas* c, void* ctx) {
    App* app = ctx;
    furi_mutex_acquire(app->m, FuriWaitForever);
    char s[48];
    canvas_set_font(c, FontPrimary);
    canvas_draw_str(c, 2, 10, "EMBER Air");
    canvas_set_font(c, FontSecondary);
    canvas_draw_str_aligned(c, 126, 10, AlignRight, AlignBottom, app->rpc ? "R1 linked" : "receive only");
    snprintf(s, sizeof(s), "%lu.%02lu MHz  %s", (unsigned long)(app->freq / 1000000),
             (unsigned long)((app->freq % 1000000) / 10000), app->preset ? "FM476" : "AM650");
    canvas_draw_str(c, 2, 24, s);
    snprintf(s, sizeof(s), "RSSI %d dBm   heard %lu", (int)app->rssi, (unsigned long)app->count);
    canvas_draw_str(c, 2, 36, s);
    int bar = (int)((app->rssi + 100.0f) * 1.2f);
    if(bar < 0) bar = 0;
    if(bar > 124) bar = 124;
    canvas_draw_frame(c, 2, 40, 124, 6);
    canvas_draw_box(c, 2, 40, bar, 6);
    canvas_draw_str(c, 2, 58, app->last[0] ? app->last : "waiting...");
    furi_mutex_release(app->m);
}

static void set_freq(App* app, uint32_t f) {
    if(!subghz_devices_is_frequency_valid(app->dev, f)) {
        send(app, "error\tfrequency");
        return;
    }
    app->freq = f;
    rx_start(app);
}

static void command(App* app, const char* t) {
    if(t[0] == 'f' && t[1] == '\t') set_freq(app, strtoul(t + 2, NULL, 10));
    else if(t[0] == 'p' && t[1] == '\t') {
        app->preset = t[2] == '1' ? 1 : 0;
        rx_start(app);
    }
}

int32_t ember_air_app(void* p) {
    App* app = malloc(sizeof(App));
    memset(app, 0, sizeof(App));
    app->q = furi_message_queue_alloc(16, sizeof(Ev));
    app->m = furi_mutex_alloc(FuriMutexTypeNormal);
    app->freq = 433920000;

    if(p && strlen(p)) {
        uint32_t ptr = 0;
        if(sscanf(p, "RPC %lX", &ptr) == 1 && ptr) {
            app->rpc = (RpcAppSystem*)ptr;
            rpc_system_app_set_callback(app->rpc, on_rpc, app);
            rpc_system_app_send_started(app->rpc);
        }
    }

    subghz_devices_init();
    app->dev = subghz_devices_get_by_name(SUBGHZ_DEVICE_CC1101_INT_NAME);
    subghz_devices_begin(app->dev);
    app->env = subghz_environment_alloc();
    subghz_environment_load_keystore(app->env, SUBGHZ_KEYSTORE_DIR_NAME);
    subghz_environment_set_protocol_registry(app->env, &subghz_protocol_registry);
    app->rx = subghz_receiver_alloc_init(app->env);
    subghz_receiver_set_filter(app->rx, SubGhzProtocolFlag_Decodable);
    subghz_receiver_set_rx_callback(app->rx, on_decode, app);
    app->worker = subghz_worker_alloc();
    subghz_worker_set_overrun_callback(app->worker, (SubGhzWorkerOverrunCallback)subghz_receiver_reset);
    subghz_worker_set_pair_callback(app->worker, (SubGhzWorkerPairCallback)subghz_receiver_decode);
    subghz_worker_set_context(app->worker, app->rx);

    app->vp = view_port_alloc();
    view_port_draw_callback_set(app->vp, on_draw, app);
    view_port_input_callback_set(app->vp, on_input, app);
    app->gui = furi_record_open(RECORD_GUI);
    gui_add_view_port(app->gui, app->vp, GuiLayerFullscreen);
    app->timer = furi_timer_alloc(on_tick, FuriTimerTypePeriodic, app);
    furi_timer_start(app->timer, furi_ms_to_ticks(250));

    rx_start(app);

    Ev ev;
    bool run = true;
    while(run) {
        if(furi_message_queue_get(app->q, &ev, FuriWaitForever) != FuriStatusOk) continue;
        switch(ev.type) {
        case EvExit:
            run = false;
            break;
        case EvTick: {
            furi_mutex_acquire(app->m, FuriWaitForever);
            app->rssi = subghz_devices_get_rssi(app->dev);
            furi_mutex_release(app->m);
            if(++app->ticks % 2 == 0) {
                char s[24];
                snprintf(s, sizeof(s), "r\t%d", (int)(app->rssi * 10));
                send(app, s);
            }
            view_port_update(app->vp);
            break;
        }
        case EvSignal: {
            if(!ev.text) break;
            furi_mutex_acquire(app->m, FuriWaitForever);
            app->count++;
            size_t n = strcspn(ev.text, "\r\n");
            if(n > sizeof(app->last) - 1) n = sizeof(app->last) - 1;
            memcpy(app->last, ev.text, n);
            app->last[n] = 0;
            furi_mutex_release(app->m);
            static char out[TEXT_MAX + 40];
            // The decoder's lines end in \r\n: plain \n travels better.
            char* w = out + snprintf(out, 40, "s\t%lu\t%d\t", (unsigned long)app->freq, (int)(app->rssi * 10));
            for(const char* r = ev.text; *r && w < out + sizeof(out) - 1; r++)
                if(*r != '\r') *w++ = (*r == '\t') ? ' ' : *r;
            *w = 0;
            free(ev.text);
            send(app, out);
            notification_message(furi_record_open(RECORD_NOTIFICATION), &sequence_blink_green_10);
            furi_record_close(RECORD_NOTIFICATION);
            view_port_update(app->vp);
            break;
        }
        case EvData:
            if(ev.text) {
                command(app, ev.text);
                free(ev.text);
            }
            view_port_update(app->vp);
            break;
        case EvKey:
            if(ev.input.type != InputTypeShort) break;
            if(ev.input.key == InputKeyBack) run = false;
            else if(ev.input.key == InputKeyLeft || ev.input.key == InputKeyRight) {
                size_t i = 0;
                while(i < FREQ_N && FREQS[i] != app->freq) i++;
                if(i >= FREQ_N) i = 6;
                i = ev.input.key == InputKeyRight ? (i + 1) % FREQ_N : (i + FREQ_N - 1) % FREQ_N;
                set_freq(app, FREQS[i]);
            } else if(ev.input.key == InputKeyOk) {
                app->preset ^= 1;
                rx_start(app);
            }
            view_port_update(app->vp);
            break;
        }
    }

    furi_timer_stop(app->timer);
    furi_timer_free(app->timer);
    rx_stop(app);
    subghz_devices_sleep(app->dev);
    subghz_devices_end(app->dev);
    subghz_devices_deinit();
    subghz_worker_free(app->worker);
    subghz_receiver_free(app->rx);
    subghz_environment_free(app->env);
    gui_remove_view_port(app->gui, app->vp);
    view_port_free(app->vp);
    furi_record_close(RECORD_GUI);
    if(app->rpc) {
        rpc_system_app_set_callback(app->rpc, NULL, NULL);
        rpc_system_app_send_exited(app->rpc);
    }
    while(furi_message_queue_get(app->q, &ev, 0) == FuriStatusOk)
        if(ev.type == EvSignal || ev.type == EvData) free(ev.text);
    furi_message_queue_free(app->q);
    furi_mutex_free(app->m);
    free(app);
    return 0;
}
