package com.google.common.collect;

/** Just what the tab list uses of Guava's Ordering. */
public abstract class Ordering<T> implements java.util.Comparator<T> {
    public <E extends T> java.util.List<E> sortedCopy(Iterable<E> items) {
        java.util.List<E> out = new java.util.ArrayList<>();
        for (E e : items) out.add(e);
        out.sort(this);
        return out;
    }
}
