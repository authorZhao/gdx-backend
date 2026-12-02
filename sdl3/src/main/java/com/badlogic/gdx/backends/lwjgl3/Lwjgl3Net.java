// [COPIED VERBATIM] from libgdx gdx-backend-lwjgl3 1.14.2 (Apache License 2.0, copyright header below). Reused by gdx-backend-sdl3: this class is GLFW-free.
// [SDL3 CHANGE] see the ctor and openURI (openURI goes through SDL_OpenURL, so this class needs neither GLFW nor AWT).
/*******************************************************************************
 * Copyright 2011 See AUTHORS file.
 * 
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * 
 *	 http://www.apache.org/licenses/LICENSE-2.0
 * 
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 ******************************************************************************/

package com.badlogic.gdx.backends.lwjgl3;

import java.net.URI;

import com.badlogic.gdx.Net;
import com.badlogic.gdx.net.NetJavaImpl;
import com.badlogic.gdx.net.NetJavaServerSocketImpl;
import com.badlogic.gdx.net.NetJavaSocketImpl;
import com.badlogic.gdx.net.ServerSocket;
import com.badlogic.gdx.net.ServerSocketHints;
import com.badlogic.gdx.net.Socket;
import com.badlogic.gdx.net.SocketHints;
import org.lwjgl.sdl.SDLMisc;

/** LWJGL implementation of the {@link Net} API, it could be reused in other Desktop backends since it doesn't depend on LWJGL.
 * @author acoppes */
public class Lwjgl3Net implements Net {

	NetJavaImpl netJavaImpl;

	// [SDL3 CHANGE] ctor param adapted from Lwjgl3ApplicationConfiguration to plain int
	public Lwjgl3Net (int maxNetThreads) {
		netJavaImpl = new NetJavaImpl(maxNetThreads);
	}

	@Override
	public void sendHttpRequest (HttpRequest httpRequest, HttpResponseListener httpResponseListener) {
		netJavaImpl.sendHttpRequest(httpRequest, httpResponseListener);
	}

	@Override
	public void cancelHttpRequest (HttpRequest httpRequest) {
		netJavaImpl.cancelHttpRequest(httpRequest);
	}

	@Override
	public boolean isHttpRequestPending (HttpRequest httpRequest) {
		return netJavaImpl.isHttpRequestPending(httpRequest);
	}

	@Override
	public ServerSocket newServerSocket (Protocol protocol, String ipAddress, int port, ServerSocketHints hints) {
		return new NetJavaServerSocketImpl(protocol, ipAddress, port, hints);
	}

	@Override
	public ServerSocket newServerSocket (Protocol protocol, int port, ServerSocketHints hints) {
		return new NetJavaServerSocketImpl(protocol, port, hints);
	}

	@Override
	public Socket newClientSocket (Protocol protocol, String host, int port, SocketHints hints) {
		return new NetJavaSocketImpl(protocol, host, port, hints);
	}

	// [SDL3 CHANGE] 交给 SDL 去打开（系统默认的浏览器 / 邮件客户端），不再走 java.awt.Desktop：
	// AWT 一进 native-image 打的包，exe 目录里就跟着来 awt.dll、jawt.dll、javaaccessbridge.dll 和一串 java.desktop 的类。
	// 原来那三个平台分支（mac 的 open、Desktop.browse、linux 的 xdg-open）SDL_OpenURL 里都有。
	// 写坏了的地址（带空格、不合法的字符）先在这儿挡掉、不交给系统：Windows 拿着它去开，会弹"你要如何打开这个东西"。
	// 下调的签名 (jlong)->jboolean 和 SDL_HasClipboardData 是同一个，native-image 的元数据里已经有。
	@Override
	public boolean openURI (String uri) {
		if (uri == null || uri.isEmpty()) return false;
		try {
			new URI(uri);
		} catch (Throwable t) {
			return false;
		}
		try {
			return SDLMisc.SDL_OpenURL(uri);
		} catch (Throwable t) {
			return false;
		}
	}
}
