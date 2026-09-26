package cn.pingyuanren.gdx.backends.sdl3;

import org.lwjgl.sdl.SDLError;

/** SDL3 后端内部小工具。 */
final class SDL3Util {

    private SDL3Util() {
    }

    /** 取最近一次 SDL 错误信息（取后清除）。 */
    static String getLastError() {
        String message = SDLError.SDL_GetError();
        SDLError.SDL_ClearError();
        return message == null ? "<null>" : message;
    }
}
