package me.ag2s.umdlib.domain;

/**
 * Cover part of the UMD file.
 *
 * @author Ray Liang (liangguanhui@qq.com)
 * 2009-12-20
 */
public class UmdCover {

    private byte[] coverData;

    public UmdCover() {
    }

    public UmdCover(byte[] coverData) {
        this.coverData = coverData;
    }

    public byte[] getCoverData() {
        return coverData;
    }

    public void setCoverData(byte[] coverData) {
        this.coverData = coverData;
    }

}
