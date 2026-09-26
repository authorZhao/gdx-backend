package cn.pingyuanren.gdx.backends.sdl3;

import com.badlogic.gdx.utils.Clipboard;
import org.lwjgl.sdl.SDLClipboard;

import static org.lwjgl.system.MemoryUtil.memUTF8;
import static org.lwjgl.sdl.SDLStdinc.nSDL_free;

/** {@link Clipboard} 的 SDL3 实现。 */
public class SDL3Clipboard implements Clipboard {

    @Override
    public boolean hasContents() {
        return SDLClipboard.SDL_HasClipboardText();
    }

    @Override
    public String getContents() {
        // SDL_GetClipboardText 返回的 char* 由调用方负责 SDL_free；
        // 这里用 n 版拿指针，复制为 Java String 后立即释放原生内存
        long ptr = SDLClipboard.nSDL_GetClipboardText();
        if (ptr == 0) return "";
        try {
            String text = memUTF8(ptr);
            return text == null ? "" : text;
        } finally {
            nSDL_free(ptr);
        }
    }

    @Override
    public void setContents(String content) {
        if (content == null) content = "";
        if (!SDLClipboard.SDL_SetClipboardText(content)) {
            throw new IllegalStateException("SDL_SetClipboardText failed: " + SDL3Util.getLastError());
        }
    }
}
