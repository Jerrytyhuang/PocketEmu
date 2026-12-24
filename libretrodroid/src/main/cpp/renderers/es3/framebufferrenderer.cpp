/*
 *     Copyright (C) 2019  Filippo Scognamiglio
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

#include "framebufferrenderer.h"
#include "es3utils.h"
#include "../../log.h"

namespace libretrodroid {

FramebufferRenderer::FramebufferRenderer(
    unsigned width,
    unsigned height,
    bool depth,
    bool stencil,
    ShaderManager::Chain shaders
) {
    this->depth = depth;
    this->stencil = stencil;
    this->width = width;
    this->height = height;
    this->shaders = std::move(shaders);

    initializeBuffers();
}

void FramebufferRenderer::onNewFrame(const void *data, unsigned width, unsigned height, size_t pitch) {
    Renderer::onNewFrame(data, width, height, pitch);

    if (isDirty) {
        initializeBuffers();
        isDirty = false;
    }
}

void FramebufferRenderer::initializeBuffers() {
    framebuffers = ES3Utils::buildShaderPasses(width, height, shaders);

    ES3Utils::deleteFramebuffer(std::move(framebuffer));
    framebuffer = ES3Utils::createFramebuffer(
        width,
        height,
        shaders.linearTexture,
        false,
        depth,
        stencil
    );
}

uintptr_t FramebufferRenderer::getTexture() {
    return framebuffer->texture;
}

uintptr_t FramebufferRenderer::getFramebuffer() {
    return framebuffer->framebuffer;
}

void FramebufferRenderer::setPixelFormat(int pixelFormat) {
    // TODO... Here we should handle 32bit framebuffers.
}

// PocketEmu：立即重建緩衝區並保留目前畫面。原本延後到下一個新畫面才重建，但核心在靜止畫面時
// 只送「重複畫面」，會一直停在舊尺寸（Dolphin 切換內部解析度時只看得到四分之一）。
void FramebufferRenderer::updateRenderedResolution(unsigned int width, unsigned int height) {
    if (this->width == width && this->height == height) return;

    auto oldWidth = (GLint) this->width, oldHeight = (GLint) this->height;
    auto oldFramebuffer = std::move(framebuffer);
    this->width = width;
    this->height = height;
    initializeBuffers();

    if (oldFramebuffer) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, oldFramebuffer->framebuffer);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer->framebuffer);
        glBlitFramebuffer(0, 0, oldWidth, oldHeight, 0, 0, (GLint) width, (GLint) height, GL_COLOR_BUFFER_BIT, GL_LINEAR);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        ES3Utils::deleteFramebuffer(std::move(oldFramebuffer));
    }
}

std::pair<float, float> FramebufferRenderer::getContentScale() {
    auto scale = [](int frame, unsigned buffer) {
        return frame > 0 && buffer > 0 && (unsigned) frame < buffer ? (float) frame / (float) buffer : 1.0F;
    };
    return { scale(lastFrameSize.first, width), scale(lastFrameSize.second, height) };
}

bool FramebufferRenderer::rendersInVideoCallback() {
    return true;
}

void FramebufferRenderer::setShaders(ShaderManager::Chain shaders) {
    if (shaders != this->shaders) {
        this->shaders = shaders;
        isDirty = true;
    }
}

Renderer::PassData FramebufferRenderer::getPassData(unsigned int layer) {
    PassData result;

    if (layer >= 0 && layer < framebuffers->size()) {
        result.framebuffer = framebuffers->at(layer)->framebuffer;
        result.width = framebuffers->at(layer)->width;
        result.height = framebuffers->at(layer)->height;
    }

    if (layer > 0 && layer < framebuffers->size() + 1) {
        result.texture = framebuffers->at(layer - 1)->texture;
    }

    return result;
}

} //namespace libretrodroid
