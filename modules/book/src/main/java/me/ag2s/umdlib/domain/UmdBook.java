package me.ag2s.umdlib.domain;

public class UmdBook {

    public int getNum() {
        return num;
    }

    public void setNum(int num) {
        this.num = num;
    }

    private int num;

    /**
     * Header Part of UMD book
     */
    private UmdHeader header = new UmdHeader();
    /**
     * Detail chapters Part of UMD book
     * (include Titles & Contents of each chapter)
     */
    private UmdChapters chapters = new UmdChapters();

    /**
     * Cover Part of UMD book (for example, and JPEG file)
     */
    private UmdCover cover = new UmdCover();

    public UmdHeader getHeader() {
        return header;
    }

    public void setHeader(UmdHeader header) {
        this.header = header;
    }

    public UmdChapters getChapters() {
        return chapters;
    }

    public void setChapters(UmdChapters chapters) {
        this.chapters = chapters;
    }

    public UmdCover getCover() {
        return cover;
    }

    public void setCover(UmdCover cover) {
        this.cover = cover;
    }

}
