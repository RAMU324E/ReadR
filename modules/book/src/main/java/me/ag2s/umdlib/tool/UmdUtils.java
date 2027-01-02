package me.ag2s.umdlib.tool;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.Inflater;

public class UmdUtils {

    private static final int BUFFER_SIZE = 8 * 1024;

    /**
     * 将编码成Unicode形式的byte[]解码成原始字符串
     *
     * @param bytes 编码成Unicode形式的byte[]
     * @return 原始字符串
     */
    public static String unicodeBytesToString(byte[] bytes) {
        //修复一些文件属性空值的问题
        if (bytes == null) {
            return "";
        }
        return new String(bytes, StandardCharsets.UTF_16LE);
    }

    /**
     * 将byte[]转化成Hex形式
     *
     * @param bArr byte[]
     * @return 目标HEX字符串
     */
    public static String toHex(byte[] bArr) {
        StringBuilder sb = new StringBuilder(bArr.length);
        String sTmp;

        for (int i = 0; i < bArr.length; i++) {
            sTmp = Integer.toHexString(0xFF & bArr[i]);
            if (sTmp.length() < 2)
                sb.append(0);
            sb.append(sTmp.toUpperCase());
        }

        return sb.toString();
    }

    /**
     * 解压缩zip的byte[]
     *
     * @param compress zippered byte[]
     * @return decompressed byte[]
     * @throws Exception 解码时失败时
     */
    public static byte[] decompress(byte[] compress) throws Exception {
        Inflater inflater = new Inflater();
        inflater.reset();
        inflater.setInput(compress);

        ByteArrayOutputStream baos = new ByteArrayOutputStream(compress.length);
        try (baos) {
            byte[] buff = new byte[BUFFER_SIZE];
            while (!inflater.finished()) {
                int count = inflater.inflate(buff);
                baos.write(buff, 0, count);
            }
        }
        inflater.end();
        return baos.toByteArray();
    }

}
