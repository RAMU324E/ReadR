package me.ag2s.epublib.util;

import java.util.Collection;

public class CollectionUtil {

    /**
     * Whether the given collection is null or has no elements.
     *
     * @param collection g
     * @return Whether the given collection is null or has no elements.
     */
    public static boolean isEmpty(Collection<?> collection) {
        return collection == null || collection.isEmpty();
    }
}
