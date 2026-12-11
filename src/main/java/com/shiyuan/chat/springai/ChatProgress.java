package com.shiyuan.chat.springai;

/** Hears how a question is going while it is being answered. */
public interface ChatProgress {

    /** What the assistant is doing now. Any text so far was not the answer. */
    void status(String text);

    /** The next piece of Claude's text. */
    void text(String delta);
}
