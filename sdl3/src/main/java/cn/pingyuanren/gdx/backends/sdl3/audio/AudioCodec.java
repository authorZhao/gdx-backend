package cn.pingyuanren.gdx.backends.sdl3.audio;

/**
 * 一种音频编码（wav / mp3 / ogg，或者应用自己注册的）。两套输出（OpenAL、SDL）都从这儿拿 PCM，
 * 所以注册一种新的，两边都能放。
 *
 * <p>自带三种：{@link WavCodec}、{@link Mp3Codec}、{@link OggCodec}。应用要加别的，{@link AudioCodecs#register(AudioCodec)}
 * （后加的先问）。</p>
 */
public interface AudioCodec {

    /**
     * 开头这几个字节像不像自己认的格式。
     *
     * @param head   数据源最开头的字节
     * @param length 实际读到的字节数
     * @param hint   数据源名字的扩展名（小写，没有就是 null）。内容和扩展名不一致的时候以内容为准；
     *               认不出内容、扩展名对得上的也可以认下来——真不对的话在 {@link #open} 里报一个像样的错
     */
    boolean detect(byte[] head, int length, String hint);

    /** 开一路解码（从头开始）。数据不是自己的、或者坏了，抛 {@code GdxRuntimeException}。 */
    PcmDecoder open(AudioSource source) throws Exception;
}
