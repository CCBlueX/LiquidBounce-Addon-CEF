/*
 *     MCEF (Minecraft Chromium Embedded Framework)
 *     Copyright (C) 2023 CinemaMod Group
 *
 *     This library is free software; you can redistribute it and/or
 *     modify it under the terms of the GNU Lesser General Public
 *     License as published by the Free Software Foundation; either
 *     version 2.1 of the License, or (at your option) any later version.
 *
 *     This library is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 *     Lesser General Public License for more details.
 *
 *     You should have received a copy of the GNU Lesser General Public
 *     License along with this library; if not, write to the Free Software
 *     Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301
 *     USA
 */

package net.ccbluex.liquidbounce.cef.frame;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.opengl.FrameBufferCache;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class CefDirectTexture extends AbstractTexture {

    void setOwnedDirectTextureId(int textureId, int width, int height) {
        this.close();

        if (textureId <= 0) {
            return;
        }

        this.texture = new DirectGlTexture(textureId, width, height);
    }

    @Override
    public void close() {
        if (this.textureView != null) {
            this.textureView.close();
            this.textureView = null;
        }

        if (this.texture != null) {
            this.texture.close();
        }
        this.texture = null;
    }

    @Override
    public GlTexture getTexture() {
        return (GlTexture) super.getTexture();
    }

    private static final class DirectGlTexture extends GlTexture {
        private static final FrameBufferCache FRAME_BUFFER_CACHE = new FrameBufferCache();

        private DirectGlTexture(int textureId, int width, int height) {
            super(
                GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST,
                "CEF Direct Texture " + textureId + " (" + width + "x" + height + ")",
                GpuFormat.RGBA8_UNORM, width, height, 1, 1, textureId, FRAME_BUFFER_CACHE
            );
        }
    }
}
