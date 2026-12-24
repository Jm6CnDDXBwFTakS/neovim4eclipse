// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.logging.Level;

import org.junit.jupiter.api.Test;

/** {@link ChangeRoute}: a change of Neovim's goes to one place, also while an editor lets go of it. */
class ChangeRouteTest {

    private final ListenerList<String> editor = new ListenerList<>("test", Level.FINE);
    private final List<String> told = new ArrayList<>();
    private final Consumer<String> listener = change -> told.add("editor");
    private boolean attached;

    private void deliver(Runnable afterTheRouteWasAsked) {
        ChangeRoute.deliver(() -> attached, () -> {
            afterTheRouteWasAsked.run();
            return editor.fire("dd");
        }, () -> told.add("document"));
    }

    @Test
    void theAttachedEditorGetsItsChange() {
        attached = true;
        editor.add(listener);
        deliver(() -> { });
        assertEquals(List.of("editor"), told);
    }

    @Test
    void anotherDocumentGetsItsOwn() {
        editor.add(listener);
        deliver(() -> { });
        assertEquals(List.of("document"), told);
    }

    /** The user switches editors between the question whose change it is and its delivery. */
    @Test
    void theDocumentGetsAChangeItsEditorNoLongerHears() {
        attached = true;
        editor.add(listener);
        deliver(() -> {
            attached = false;
            editor.remove(listener);
        });
        assertEquals(List.of("document"), told);
    }

    /** The editor has let go but still hears: it passes the change on, so the document must not get it twice. */
    @Test
    void aChangeTheEditorStillHeardAsItLetGoGoesOnlyThere() {
        attached = true;
        editor.add(listener);
        deliver(() -> attached = false);
        assertEquals(List.of("editor"), told);
    }

    /** An editor just attached: its document is about to be written into the buffer. */
    @Test
    void aChangeBeforeTheEditorFollowsNeovimIsLost() {
        attached = true;
        deliver(() -> { });
        assertEquals(List.of(), told);
    }
}
