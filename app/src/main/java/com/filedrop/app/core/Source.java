package com.filedrop.app.core;

import java.io.IOException;
import java.io.InputStream;

/** A file that can be sent. open() must return a fresh stream from byte 0. */
public interface Source {
    String name();
    long size();
    long modified();
    InputStream open() throws IOException;
}
