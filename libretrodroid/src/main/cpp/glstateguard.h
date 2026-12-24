/*
 * PocketEmu：硬體加速核心（例如 Dolphin）會快取自己設定過的 OpenGL ES 狀態，前端畫完後必須還原；
 * 核心留下的狀態（VAO、VBO、取樣器、混合、裁切…）也不能影響前端的繪製。
 * RetroArch 用另一個共享 context 隔離，這裡改成在前端繪製前保存、重設，結束時還原。
 */
#ifndef LIBRETRODROID_GLSTATEGUARD_H
#define LIBRETRODROID_GLSTATEGUARD_H

#include <GLES3/gl3.h>

namespace libretrodroid {

class GLStateGuard {
public:
    explicit GLStateGuard(bool active) : active(active) {
        if (!active) return;
        for (int i = 0; i < CAP_COUNT; ++i) { caps[i] = glIsEnabled(CAPS[i]); glDisable(CAPS[i]); }
        glGetIntegerv(GL_VERTEX_ARRAY_BINDING, &vao);
        glGetIntegerv(GL_ARRAY_BUFFER_BINDING, &vbo);
        glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &pbo);
        glGetIntegerv(GL_CURRENT_PROGRAM, &program);
        glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &drawFbo);
        glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &readFbo);
        glGetIntegerv(GL_RENDERBUFFER_BINDING, &rbo);
        glGetIntegerv(GL_VIEWPORT, viewport);
        glGetBooleanv(GL_COLOR_WRITEMASK, colorMask);
        glGetBooleanv(GL_DEPTH_WRITEMASK, &depthMask);
        glGetFloatv(GL_COLOR_CLEAR_VALUE, clearColor);
        glGetIntegerv(GL_ACTIVE_TEXTURE, &activeTexture);
        for (int u = 0; u < UNITS; ++u) {
            glActiveTexture(GL_TEXTURE0 + u);
            glGetIntegerv(GL_TEXTURE_BINDING_2D, &textures[u]);
            glGetIntegerv(GL_SAMPLER_BINDING, &samplers[u]);
            glBindSampler(u, 0);
        }
        glActiveTexture(GL_TEXTURE0);
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        glDepthMask(GL_TRUE);
    }

    ~GLStateGuard() {
        if (!active) return;
        for (int u = 0; u < UNITS; ++u) {
            glActiveTexture(GL_TEXTURE0 + u);
            glBindTexture(GL_TEXTURE_2D, textures[u]);
            glBindSampler(u, samplers[u]);
        }
        glActiveTexture(activeTexture);
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, pbo);
        glUseProgram(program);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFbo);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, readFbo);
        glBindRenderbuffer(GL_RENDERBUFFER, rbo);
        glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        glColorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3]);
        glDepthMask(depthMask);
        glClearColor(clearColor[0], clearColor[1], clearColor[2], clearColor[3]);
        for (int i = 0; i < CAP_COUNT; ++i) caps[i] ? glEnable(CAPS[i]) : glDisable(CAPS[i]);
    }

    GLStateGuard(const GLStateGuard&) = delete;
    GLStateGuard& operator=(const GLStateGuard&) = delete;

private:
    static constexpr GLenum CAPS[] = {
        GL_BLEND, GL_CULL_FACE, GL_DEPTH_TEST, GL_SCISSOR_TEST, GL_STENCIL_TEST,
        GL_POLYGON_OFFSET_FILL, GL_RASTERIZER_DISCARD, GL_SAMPLE_ALPHA_TO_COVERAGE, GL_SAMPLE_COVERAGE,
    };
    static constexpr int CAP_COUNT = sizeof(CAPS) / sizeof(CAPS[0]);
    static constexpr int UNITS = 2; // 前端的著色器最多用兩個貼圖單元

    bool active;
    GLboolean caps[CAP_COUNT] {}, colorMask[4] {}, depthMask = GL_TRUE;
    GLint vao = 0, vbo = 0, pbo = 0, program = 0, drawFbo = 0, readFbo = 0, rbo = 0, activeTexture = GL_TEXTURE0;
    GLint viewport[4] {}, textures[UNITS] {}, samplers[UNITS] {};
    GLfloat clearColor[4] {};
};

} //namespace libretrodroid

#endif
