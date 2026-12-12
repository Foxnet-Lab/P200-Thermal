/* Minimal Linux viewer for the P200, ported from the Android app's UVC path.
 * Build: gcc tools/p200_view.c -Iinclude -Ibuild-linux/include -Lbuild-linux \
 *          -luvc -lusb-1.0 -lpthread $(pkg-config --cflags --libs sdl2) -o p200_view
 * Keys: q/ESC quit, b cycle brightness writes, r read controls.
 */
#include "libuvc/libuvc.h"
#include <SDL2/SDL.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static SDL_mutex *frame_lock;
static uint8_t *frame_rgb;      /* BGR24, matching SDL PIXELFORMAT_BGR24 */
static int frame_w, frame_h;
static volatile int have_frame;
static volatile unsigned frame_count;

static void cb(uvc_frame_t *frame, void *ptr) {
  (void) ptr;
  uvc_frame_t *bgr = uvc_allocate_frame(frame->width * frame->height * 3);
  if (!bgr) return;
  if (uvc_any2bgr(frame, bgr) == 0) {
    SDL_LockMutex(frame_lock);
    if (frame_w != (int) frame->width || frame_h != (int) frame->height ||
        !frame_rgb) {
      free(frame_rgb);
      frame_w = frame->width; frame_h = frame->height;
      frame_rgb = malloc((size_t) frame_w * frame_h * 3);
    }
    if (frame_rgb) {
      memcpy(frame_rgb, bgr->data, (size_t) frame_w * frame_h * 3);
      have_frame = 1;
      if (++frame_count % 60 == 0)
        printf("frame %u: %ux%u, %zu bytes\n", frame_count, frame->width,
               frame->height, frame->data_bytes);
    }
    SDL_UnlockMutex(frame_lock);
  }
  uvc_free_frame(bgr);
}

static void show_controls(uvc_device_handle_t *h) {
  const struct { uint8_t u, s; const char *name; } list[] = {
    {1, 2, "CT sel2"}, {1, 4, "CT sel4"},
    {2, 2, "brightness"}, {10, 1, "XU sel1"}
  };
  for (unsigned i = 0; i < sizeof(list)/sizeof(list[0]); i++) {
    uint8_t b[8] = {0};
    int len = uvc_get_ctrl_len(h, list[i].u, list[i].s);
    int width = (len > 0 && len <= 8) ? len : 2;
    int n = uvc_get_ctrl(h, list[i].u, list[i].s, b, width, UVC_GET_CUR);
    printf("%-12s len=%d cur=", list[i].name, len);
    for (int k = 0; k < n && k < 8; k++) printf("%02x ", b[k]);
    printf("\n");
  }
}

int main(void) {
  uvc_context_t *ctx; uvc_device_t *dev; uvc_device_handle_t *h;
  uvc_stream_ctrl_t ctrl;
  uvc_error_t res;
  SDL_Window *win = NULL;
  SDL_Renderer *ren = NULL;
  SDL_Texture *tex = NULL;
  int running = 1;
  int bright_step = 0;

  if ((res = uvc_init(&ctx, NULL)) < 0) { uvc_perror(res, "init"); return 1; }
  if ((res = uvc_find_device(ctx, &dev, 0x12d1, 0x4341, NULL)) < 0) {
    uvc_perror(res, "find"); return 1;
  }
  if ((res = uvc_open(dev, &h)) < 0) { uvc_perror(res, "open"); return 1; }

  show_controls(h);

  if ((res = uvc_get_stream_ctrl_format_size(h, &ctrl, UVC_FRAME_FORMAT_MJPEG,
                                              1280, 720, 30)) < 0) {
    uvc_perror(res, "stream_ctrl"); return 1;
  }
  frame_lock = SDL_CreateMutex();
  if ((res = uvc_start_streaming(h, &ctrl, cb, NULL, 0)) < 0) {
    uvc_perror(res, "start_streaming"); return 1;
  }

  if (SDL_Init(SDL_INIT_VIDEO) != 0) { fprintf(stderr, "SDL: %s\n", SDL_GetError()); return 1; }
  win = SDL_CreateWindow("P200 thermal", SDL_WINDOWPOS_CENTERED,
                         SDL_WINDOWPOS_CENTERED, 1280, 720, 0);
  ren = SDL_CreateRenderer(win, -1, SDL_RENDERER_ACCELERATED);
  tex = SDL_CreateTexture(ren, SDL_PIXELFORMAT_BGR24, SDL_TEXTUREACCESS_STREAMING,
                          1280, 720);

  printf("Viewer running. q/ESC quit, b brightness write, r read controls\n");
  while (running) {
    SDL_Event e;
    while (SDL_PollEvent(&e)) {
      if (e.type == SDL_QUIT) running = 0;
      else if (e.type == SDL_KEYDOWN) {
        if (e.key.keysym.sym == SDLK_q || e.key.keysym.sym == SDLK_ESCAPE) running = 0;
        else if (e.key.keysym.sym == SDLK_r) show_controls(h);
        else if (e.key.keysym.sym == SDLK_b) {
          const int vals[] = {0, 25, 50, 75, 100};
          int v = vals[bright_step++ % 5];
          uint8_t data[2] = {(uint8_t) v, 0};
          int w = uvc_set_ctrl(h, 2, 2, data, 2);
          uint8_t back[2] = {0};
          int n = uvc_get_ctrl(h, 2, 2, back, 2, UVC_GET_CUR);
          printf("brightness set %d -> write=%d cur=%02x %02x\n", v, w, back[0], back[1]);
          (void) n;
        }
      }
    }
    SDL_LockMutex(frame_lock);
    if (have_frame) {
      SDL_UpdateTexture(tex, NULL, frame_rgb, frame_w * 3);
      have_frame = 0;
    }
    SDL_UnlockMutex(frame_lock);
    SDL_RenderCopy(ren, tex, NULL, NULL);
    SDL_RenderPresent(ren);
    SDL_Delay(16);
  }

  uvc_stop_streaming(h);
  SDL_DestroyTexture(tex); SDL_DestroyRenderer(ren); SDL_DestroyWindow(win);
  SDL_Quit();
  uvc_close(h); uvc_unref_device(dev); uvc_exit(ctx);
  SDL_DestroyMutex(frame_lock);
  free(frame_rgb);
  return 0;
}
