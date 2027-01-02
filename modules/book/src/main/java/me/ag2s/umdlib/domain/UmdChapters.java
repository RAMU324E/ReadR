package me.ag2s.umdlib.domain;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import me.ag2s.umdlib.tool.UmdUtils;

/**
 * It includes all titles and contents of each chapter in the UMD file.
 * And the content has been compressed by zlib.
 *
 * @author Ray Liang (liangguanhui@qq.com)
 * 2009-12-20
 */
public class UmdChapters {

    private int TotalContentLen;

    public List<byte[]> getTitles() {
        return titles;
    }

    private final List<byte[]> titles = new ArrayList<>();
    public List<Integer> contentLengths = new ArrayList<>();
    public ByteArrayOutputStream contents = new ByteArrayOutputStream();

    public void addTitle(byte[] s) {
        titles.add(s);
    }

    public void addContentLength(Integer integer) {
        contentLengths.add(integer);
    }

    public byte[] getContent(int index) {
        int st = contentLengths.get(index);
        byte[] b = contents.toByteArray();
        int end = index + 1 < contentLengths.size() ? contentLengths.get(index + 1) : getTotalContentLen();
        byte[] bAr = new byte[end - st];
        System.arraycopy(b, st, bAr, 0, bAr.length);
        return bAr;
    }

    public String getContentString(int index) {
        return UmdUtils.unicodeBytesToString(getContent(index)).replace((char) 0x2029, '\n');
    }

    public String getTitle(int index) {
        return UmdUtils.unicodeBytesToString(titles.get(index));
    }

    public int getTotalContentLen() {
        return TotalContentLen;
    }

    public void setTotalContentLen(int totalContentLen) {
        TotalContentLen = totalContentLen;
    }
}
