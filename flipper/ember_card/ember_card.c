// SPDX-License-Identifier: GPL-3.0-or-later
// EMBER Card: reads what kind of card it is and its number (UID / ID) for the EMBER R1 — NFC 13.56 MHz or
// RFID 125 kHz, one at a time. Read only: no key search, no sector reads, no emulation, no writing.
// Over Bluetooth RPC (args "RPC <ptr>") it sends tab-separated lines by data exchange:
//   hello <mode>                           mode: nfc | rfid | off
//   c nfc <type> <uid hex> <details>       e.g. «Mifare Classic 1K», «04A1B2C3», «ATQA 0004 · SAK 08»
//   c rfid <protocol> <data hex> <details> e.g. «EM4100», «0A00112233», «EM-Micro · FC: 0 Card: 4386»
// and takes "m <mode>". On its own: OK switches NFC / RFID, Back exits.

#include <furi.h>
#include <furi_hal.h>
#include <gui/gui.h>
#include <notification/notification_messages.h>
#include <rpc/rpc_app.h>
#include <nfc/nfc.h>
#include <nfc/nfc_scanner.h>
#include <nfc/nfc_device.h>
#include <nfc/protocols/iso14443_3a/iso14443_3a_poller_sync.h>
#include <lfrfid/lfrfid_worker.h>
#include <lfrfid/protocols/lfrfid_protocols.h>
#include <toolbox/protocols/protocol_dict.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>

#define TEXT_MAX 200
#define MAX_PROTOCOLS 8

typedef enum { ModeOff, ModeNfc, ModeRfid } Mode;
typedef enum { EvExit, EvKey, EvData, EvNfc, EvRfid, EvTick } EvType;

// Small: made on other threads' stacks; text travels on the heap.
typedef struct {
    EvType type;
    InputEvent input;
    char* text;
    uint8_t n;
    uint8_t protocols[MAX_PROTOCOLS]; // NFC: what was detected; RFID: protocols[0] is the ProtocolId
} Ev;

typedef struct {
    FuriMessageQueue* q;
    Gui* gui;
    ViewPort* vp;
    FuriMutex* m;
    FuriTimer* timer;
    RpcAppSystem* rpc;
    Mode mode;
    // NFC
    Nfc* nfc;
    NfcScanner* scanner;
    bool scanning;
    // RFID
    ProtocolDict* dict;
    LFRFIDWorker* worker;
    bool reading;
    // shown
    char last_type[32];
    char last_id[40];
    uint32_t count;
    uint32_t pause_until; // ticks: a moment's rest after a read, so one touch is one read
} App;

static const char* mode_name(Mode m) {
    return m == ModeNfc ? "nfc" : m == ModeRfid ? "rfid" : "off";
}

static void send(App* app, const char* s) {
    if(app->rpc) rpc_system_app_exchange_data(app->rpc, (const uint8_t*)s, strlen(s));
}

static void hex(const uint8_t* b, size_t n, char* out, size_t cap) {
    size_t w = 0;
    for(size_t i = 0; i < n && w + 2 < cap; i++) w += snprintf(out + w, cap - w, "%02X", b[i]);
    out[w] = 0;
}

// ---- NFC ----

static void on_nfc(NfcScannerEvent event, void* ctx) {
    App* app = ctx;
    if(event.type != NfcScannerEventTypeDetected) return;
    Ev ev = {.type = EvNfc};
    ev.n = event.data.protocol_num < MAX_PROTOCOLS ? event.data.protocol_num : MAX_PROTOCOLS;
    for(uint8_t i = 0; i < ev.n; i++) ev.protocols[i] = event.data.protocols[i];
    furi_message_queue_put(app->q, &ev, 0);
}

static void scan_on(App* app) {
    if(app->scanning || !app->scanner) return;
    nfc_scanner_start(app->scanner, on_nfc, app);
    app->scanning = true;
}

static void scan_off(App* app) {
    if(!app->scanning) return;
    nfc_scanner_stop(app->scanner);
    app->scanning = false;
}

/** From SAK (ISO 14443-3A) to a name people know. */
static const char* type_of(uint8_t sak) {
    switch(sak) {
    case 0x00: return "Mifare Ultralight / NTAG";
    case 0x08: return "Mifare Classic 1K";
    case 0x09: return "Mifare Mini";
    case 0x18: return "Mifare Classic 4K";
    case 0x10: case 0x11: return "Mifare Plus";
    case 0x20: return "ISO 14443-4A";
    case 0x28: case 0x38: return "SmartMX + Classic";
    default: return "ISO 14443-3A";
    }
}

static void nfc_read(App* app, const Ev* ev) {
    scan_off(app);
    bool a = false;
    char names[96] = {0};
    for(uint8_t i = 0; i < ev->n; i++) {
        // All of these sit on ISO 14443-3A: their UID reads the same way.
        switch(ev->protocols[i]) {
        case NfcProtocolIso14443_3a: case NfcProtocolIso14443_4a: case NfcProtocolMfUltralight:
        case NfcProtocolMfClassic: case NfcProtocolMfPlus: case NfcProtocolMfDesfire:
            a = true;
            break;
        default:
            break;
        }
        const char* nm = nfc_device_get_protocol_name((NfcProtocol)ev->protocols[i]);
        if(nm && strlen(names) + strlen(nm) + 4 < sizeof(names)) {
            if(names[0]) strlcat(names, ", ", sizeof(names));
            strlcat(names, nm, sizeof(names));
        }
    }
    static char out[TEXT_MAX + 64];
    if(a) {
        Iso14443_3aData* d = iso14443_3a_alloc();
        if(iso14443_3a_poller_sync_read(app->nfc, d) == Iso14443_3aErrorNone) {
            size_t n = 0;
            const uint8_t* uid = iso14443_3a_get_uid(d, &n);
            uint8_t atqa[2] = {0};
            iso14443_3a_get_atqa(d, atqa);
            uint8_t sak = iso14443_3a_get_sak(d);
            char id[40];
            hex(uid, n, id, sizeof(id));
            snprintf(out, sizeof(out), "c\tnfc\t%s\t%s\tATQA %02X%02X · SAK %02X · %s", type_of(sak), id, atqa[0], atqa[1], sak, names);
            furi_mutex_acquire(app->m, FuriWaitForever);
            strncpy(app->last_type, type_of(sak), sizeof(app->last_type) - 1);
            strncpy(app->last_id, id, sizeof(app->last_id) - 1);
            app->count++;
            furi_mutex_release(app->m);
        } else {
            snprintf(out, sizeof(out), "c\tnfc\t%s\t\tno UID read", names[0] ? names : "NFC");
        }
        iso14443_3a_free(d);
    } else {
        // Other kinds (ISO 15693, FeliCa, 14443-B…): the kind only.
        snprintf(out, sizeof(out), "c\tnfc\t%s\t\t", names[0] ? names : "NFC");
        furi_mutex_acquire(app->m, FuriWaitForever);
        strncpy(app->last_type, names[0] ? names : "NFC", sizeof(app->last_type) - 1);
        app->last_id[0] = 0;
        app->count++;
        furi_mutex_release(app->m);
    }
    send(app, out);
    notification_message(furi_record_open(RECORD_NOTIFICATION), &sequence_success);
    furi_record_close(RECORD_NOTIFICATION);
    app->pause_until = furi_get_tick() + furi_ms_to_ticks(1500);
}

// ---- RFID 125 kHz ----

static void on_rfid(LFRFIDWorkerReadResult result, ProtocolId protocol, void* ctx) {
    App* app = ctx;
    if(result != LFRFIDWorkerReadDone) return;
    Ev ev = {.type = EvRfid, .n = 1};
    ev.protocols[0] = (uint8_t)protocol;
    furi_message_queue_put(app->q, &ev, 0);
}

static void rfid_start(App* app) {
    if(app->reading || !app->worker) return;
    lfrfid_worker_read_start(app->worker, LFRFIDWorkerReadTypeAuto, on_rfid, app);
    app->reading = true;
}

static void rfid_stop(App* app) {
    if(!app->reading) return;
    lfrfid_worker_stop(app->worker);
    app->reading = false;
}

static void rfid_read(App* app, ProtocolId p) {
    rfid_stop(app);
    uint8_t data[16] = {0};
    size_t n = protocol_dict_get_data_size(app->dict, p);
    if(n > sizeof(data)) n = sizeof(data);
    protocol_dict_get_data(app->dict, p, data, n);
    char id[40];
    hex(data, n, id, sizeof(id));
    FuriString* brief = furi_string_alloc();
    protocol_dict_render_brief_data(app->dict, brief, p);
    furi_string_replace_all(brief, "\n", " · ");
    furi_string_replace_all(brief, "\r", "");
    furi_string_replace_all(brief, "\t", " ");
    const char* name = protocol_dict_get_name(app->dict, p);
    static char out[TEXT_MAX + 64];
    snprintf(out, sizeof(out), "c\trfid\t%s\t%s\t%s · %s", name, id, protocol_dict_get_manufacturer(app->dict, p),
             furi_string_get_cstr(brief));
    furi_string_free(brief);
    furi_mutex_acquire(app->m, FuriWaitForever);
    strncpy(app->last_type, name, sizeof(app->last_type) - 1);
    strncpy(app->last_id, id, sizeof(app->last_id) - 1);
    app->count++;
    furi_mutex_release(app->m);
    send(app, out);
    notification_message(furi_record_open(RECORD_NOTIFICATION), &sequence_success);
    furi_record_close(RECORD_NOTIFICATION);
    app->pause_until = furi_get_tick() + furi_ms_to_ticks(1500);
}

// ---- Mode ----

// NFC and 125 kHz share the Flipper's radio front end: only one reader exists at a time. Leaving a mode frees its
// reader (freeing the RFID worker waits for its thread), so the other one never starts on a busy front end.
static void readers_free(App* app) {
    scan_off(app);
    rfid_stop(app);
    if(app->worker) {
        lfrfid_worker_stop_thread(app->worker);
        lfrfid_worker_free(app->worker);
        app->worker = NULL;
    }
    if(app->dict) {
        protocol_dict_free(app->dict);
        app->dict = NULL;
    }
    if(app->scanner) {
        nfc_scanner_free(app->scanner);
        app->scanner = NULL;
    }
    if(app->nfc) {
        nfc_free(app->nfc);
        app->nfc = NULL;
    }
}

static void set_mode(App* app, Mode m) {
    if(m != app->mode) {
        readers_free(app);
        if(m == ModeNfc) {
            app->nfc = nfc_alloc();
            app->scanner = nfc_scanner_alloc(app->nfc);
        } else if(m == ModeRfid) {
            app->dict = protocol_dict_alloc(lfrfid_protocols, LFRFIDProtocolMax);
            app->worker = lfrfid_worker_alloc(app->dict);
            lfrfid_worker_start_thread(app->worker);
        }
    }
    app->pause_until = 0;
    app->mode = m;
    if(m == ModeNfc) scan_on(app);
    else if(m == ModeRfid) rfid_start(app);
    char s[24];
    snprintf(s, sizeof(s), "hello\t%s", mode_name(m));
    send(app, s);
}

// ---- Plumbing ----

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
        size_t n = event->data.bytes.size < TEXT_MAX - 1 ? event->data.bytes.size : TEXT_MAX - 1;
        ev.type = EvData;
        ev.text = malloc(n + 1);
        memcpy(ev.text, event->data.bytes.ptr, n);
        ev.text[n] = 0;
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
    canvas_set_font(c, FontPrimary);
    canvas_draw_str(c, 2, 10, "EMBER Card");
    canvas_set_font(c, FontSecondary);
    canvas_draw_str_aligned(c, 126, 10, AlignRight, AlignBottom, app->rpc ? "R1 linked" : "read only");
    canvas_draw_str(c, 2, 24, app->mode == ModeNfc ? "NFC: hold a card to the back" : app->mode == ModeRfid ? "125 kHz: hold a card to the back" : "Off");
    canvas_draw_str(c, 2, 38, app->last_type[0] ? app->last_type : "waiting...");
    canvas_draw_str(c, 2, 50, app->last_id);
    canvas_draw_str(c, 2, 62, "OK: NFC / 125 kHz");
    furi_mutex_release(app->m);
}

int32_t ember_card_app(void* p) {
    App* app = malloc(sizeof(App));
    memset(app, 0, sizeof(App));
    app->q = furi_message_queue_alloc(8, sizeof(Ev));
    app->m = furi_mutex_alloc(FuriMutexTypeNormal);

    if(p && strlen(p)) {
        uint32_t ptr = 0;
        if(sscanf(p, "RPC %lX", &ptr) == 1 && ptr) {
            app->rpc = (RpcAppSystem*)ptr;
            rpc_system_app_set_callback(app->rpc, on_rpc, app);
            rpc_system_app_send_started(app->rpc);
        }
    }

    app->vp = view_port_alloc();
    view_port_draw_callback_set(app->vp, on_draw, app);
    view_port_input_callback_set(app->vp, on_input, app);
    app->gui = furi_record_open(RECORD_GUI);
    gui_add_view_port(app->gui, app->vp, GuiLayerFullscreen);
    app->timer = furi_timer_alloc(on_tick, FuriTimerTypePeriodic, app);
    furi_timer_start(app->timer, furi_ms_to_ticks(250));

    app->mode = ModeOff;
    set_mode(app, app->rpc ? ModeOff : ModeNfc); // over RPC the R1 says which

    Ev ev;
    bool run = true;
    while(run) {
        if(furi_message_queue_get(app->q, &ev, FuriWaitForever) != FuriStatusOk) continue;
        switch(ev.type) {
        case EvExit:
            run = false;
            break;
        case EvNfc:
            if(app->mode == ModeNfc && app->scanning) nfc_read(app, &ev);
            break;
        case EvRfid:
            if(app->mode == ModeRfid && app->reading) rfid_read(app, (ProtocolId)ev.protocols[0]);
            break;
        case EvTick:
            // Back to listening after the rest that follows a read.
            if(app->pause_until && furi_get_tick() > app->pause_until) {
                app->pause_until = 0;
                if(app->mode == ModeNfc) scan_on(app);
                else if(app->mode == ModeRfid) rfid_start(app);
            }
            break;
        case EvData:
            if(ev.text) {
                if(ev.text[0] == 'm' && ev.text[1] == '\t')
                    set_mode(app, !strcmp(ev.text + 2, "nfc") ? ModeNfc : !strcmp(ev.text + 2, "rfid") ? ModeRfid : ModeOff);
                free(ev.text);
            }
            break;
        case EvKey:
            if(ev.input.type != InputTypeShort) break;
            if(ev.input.key == InputKeyBack) run = false;
            else if(ev.input.key == InputKeyOk) set_mode(app, app->mode == ModeNfc ? ModeRfid : ModeNfc);
            break;
        }
        view_port_update(app->vp);
    }

    furi_timer_stop(app->timer);
    furi_timer_free(app->timer);
    readers_free(app);
    gui_remove_view_port(app->gui, app->vp);
    view_port_free(app->vp);
    furi_record_close(RECORD_GUI);
    if(app->rpc) {
        rpc_system_app_set_callback(app->rpc, NULL, NULL);
        rpc_system_app_send_exited(app->rpc);
    }
    while(furi_message_queue_get(app->q, &ev, 0) == FuriStatusOk)
        if(ev.type == EvData) free(ev.text);
    furi_message_queue_free(app->q);
    furi_mutex_free(app->m);
    free(app);
    return 0;
}
