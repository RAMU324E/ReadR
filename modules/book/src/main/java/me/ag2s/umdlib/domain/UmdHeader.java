package me.ag2s.umdlib.domain;


import androidx.annotation.NonNull;

/**
 * Header of UMD file.
 * It includes a lot of properties of header.
 * All the properties are String type.
 *
 * @author Ray Liang (liangguanhui@qq.com)
 * 2009-12-20
 */
public class UmdHeader {
    public byte getUmdType() {
        return umdType;
    }

    public void setUmdType(byte umdType) {
        this.umdType = umdType;
    }

    private byte umdType;
    private String title;

    private String author;

    private String year;

    private String month;

    private String day;

    private String bookType;

    private String bookMan;

    private String shopKeeper;


    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getAuthor() {
        return author;
    }

    public void setAuthor(String author) {
        this.author = author;
    }

    public String getBookMan() {
        return bookMan;
    }

    public void setBookMan(String bookMan) {
        this.bookMan = bookMan;
    }

    public String getShopKeeper() {
        return shopKeeper;
    }

    public void setShopKeeper(String shopKeeper) {
        this.shopKeeper = shopKeeper;
    }

    public String getYear() {
        return year;
    }

    public void setYear(String year) {
        this.year = year;
    }

    public String getMonth() {
        return month;
    }

    public void setMonth(String month) {
        this.month = month;
    }

    public String getDay() {
        return day;
    }

    public void setDay(String day) {
        this.day = day;
    }

    public String getBookType() {
        return bookType;
    }

    public void setBookType(String bookType) {
        this.bookType = bookType;
    }

    @Override
    @NonNull
    public String toString() {
        return "UmdHeader{" +
                "umdType=" + umdType +
                ", title='" + title + '\'' +
                ", author='" + author + '\'' +
                ", year='" + year + '\'' +
                ", month='" + month + '\'' +
                ", day='" + day + '\'' +
                ", bookType='" + bookType + '\'' +
                ", bookMan='" + bookMan + '\'' +
                ", shopKeeper='" + shopKeeper + '\'' +
                '}';
    }
}
