// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The Eclipse side of the per-document Neovim buffers: which editors show each document, and so
 * which {@link DocumentBuffer} each editor uses. {@link DocumentBuffers} is the Neovim side (which
 * buffers exist in a session, and which one is attached); this class only keeps the bookkeeping that
 * decides when a buffer is shared, found and given up.
 *
 * <h2>The rules</h2>
 * <ul>
 *   <li><b>Shared:</b> two editors on one document (<em>Window → Editor → Clone</em>, or a multi-page
 *       editor and a plain one on the same file) get the same buffer, so they share undo history
 *       and marks, as two Vim windows on one buffer do.</li>
 *   <li><b>Found:</b> when Neovim switches to buffer N by itself ({@code Ctrl-O} across files,
 *       {@code 'A}, {@code :b N}), {@link #editorShowing} names the editor Eclipse should activate:
 *       the <em>first one opened</em> on that document that is still open, so the choice does not
 *       depend on hash order.</li>
 *   <li><b>Given up:</b> a buffer is reference-counted by its editors. {@link #remove} returns it
 *       once its last editor closed, and the caller wipes it in Neovim
 *       ({@link NeovimSession#closeBufferAsync}). Example: {@code A.java} open in editors 1 and 2;
 *       closing 1 returns nothing, closing 2 returns {@code A.java}'s buffer.</li>
 * </ul>
 *
 * <p>Why generic: the document and editor types are Eclipse's ({@code IDocument},
 * {@code IEditorPart}), which {@code core/} must not import. As type parameters they keep this class
 * free of Eclipse, so {@code tests/unit} tests it with plain strings, while
 * {@code editor/EditorAttachManager} keeps only the workbench glue (listeners, multi-page tabs).
 *
 * <p>Not thread-safe: the caller guards every call (the attach manager uses its own lock).
 *
 * @param <D> the document type; compared with {@code equals} and {@code hashCode}
 * @param <E> the editor type; compared with {@code equals} and {@code hashCode}
 */
public final class EditorBuffers<D, E> {

    /** An editor that shows the document Neovim switched to. */
    public record Showing<D, E>(D document, E editor) {
    }

    /** A document's buffer and its editors, in the order they were opened. */
    private static final class Entry<E> {
        final DocumentBuffer buffer;
        final Set<E> editors = new LinkedHashSet<>();

        Entry(DocumentBuffer buffer) {
            this.buffer = buffer;
        }
    }

    /** Insertion-ordered as well, so that every lookup is repeatable. */
    private final Map<D, Entry<E>> documents = new LinkedHashMap<>();

    /**
     * Records that {@code editor} shows {@code document} and returns the document's buffer: the
     * existing one when another editor already shows it, else a new one named {@code name.get()}.
     * Adding the same pair again changes nothing (an editor keeps its place in the order).
     *
     * @param name the buffer name, normally the file path; asked for only when a buffer is created
     */
    public DocumentBuffer add(D document, E editor, Supplier<String> name) {
        Entry<E> entry = documents.computeIfAbsent(document, d -> new Entry<>(new DocumentBuffer(name.get())));
        entry.editors.add(editor);
        return entry.buffer;
    }

    /** Every document with a buffer, each with the first editor opened on it, in the order they were added. */
    public List<Showing<D, E>> all() {
        List<Showing<D, E>> all = new ArrayList<>();
        documents.forEach((document, entry) -> all.add(new Showing<>(document, entry.editors.iterator().next())));
        return all;
    }

    /** The buffer of {@code document}, or empty when no editor showing it was attached yet. */
    public Optional<DocumentBuffer> bufferOf(D document) {
        Entry<E> entry = documents.get(document);
        return entry == null ? Optional.empty() : Optional.of(entry.buffer);
    }

    /**
     * The editor to activate when Neovim switched to buffer {@code bufnr} by itself, or empty when no
     * open editor shows that buffer (then Neovim is sent back to the attached buffer).
     *
     * @param openInSession whether a buffer exists in the current Neovim session. A buffer from a
     *        Neovim that was restarted has a stale number that may now belong to another buffer, so
     *        it must not match. The editor passes {@code b -> b.isOpenIn(session)}.
     */
    public Optional<Showing<D, E>> editorShowing(int bufnr, Predicate<DocumentBuffer> openInSession) {
        for (Map.Entry<D, Entry<E>> e : documents.entrySet()) {
            Entry<E> entry = e.getValue();
            if (entry.buffer.bufnr() == bufnr && openInSession.test(entry.buffer)) {
                return Optional.of(new Showing<>(e.getKey(), entry.editors.iterator().next()));
            }
        }
        return Optional.empty();
    }

    /**
     * The editor a command run in buffer {@code bufnr} is for: {@code focused} when it shows that
     * buffer, else the first editor opened on it, or empty when no open editor shows it (a float's
     * or a picker's own buffer, or a command that names none), and the command is the focused
     * editor's.
     *
     * <p>Why not simply the focused one: Neovim handles keys typed ahead, a mapping or a macro before
     * Eclipse has followed its first step. Example: a.txt with unsaved changes has the focus and
     * b.txt is open; {@code :e b.txt}, {@code :q!}. The {@code :q!} ran in b.txt, and by the focus it
     * closed a.txt and threw its changes away. The window the command ran in cannot tell: the same
     * window went from one file to the other.
     *
     * @param openInSession as for {@link #editorShowing(int, Predicate)}
     */
    public Optional<Showing<D, E>> ranIn(int bufnr, Predicate<DocumentBuffer> openInSession, E focused) {
        return editorShowing(bufnr, openInSession)
                .map(first -> documents.get(first.document()).editors.contains(focused)
                        ? new Showing<>(first.document(), focused) : first);
    }

    /**
     * The editor showing {@code buffer} itself, whatever its number is now: the first one opened on
     * its document that is still open, as for {@link #editorShowing(int, Predicate)}; empty when no
     * open editor shows it (they all closed since, or the document has a new buffer).
     *
     * <p>Why by the buffer: for a buffer Neovim reported closed, the number may have changed between
     * the report and this lookup. Example: a plug-in wipes buffer 5 of {@code A.java} while its
     * editor's show is queued; the show makes the buffer anew as 7 ({@code DocumentBuffers.show}).
     * The report named the document while it was 5 ({@code DocumentBuffers.onClosed}), and this
     * finds its editor at 7, where {@code editorShowing(5, ...)} finds none.
     */
    public Optional<Showing<D, E>> editorShowing(DocumentBuffer buffer) {
        return editorShowing(buffer, editor -> false);
    }

    /**
     * The editor showing {@code buffer} that is {@code wanted}, else the first one opened on its
     * document. Example: {@code A.java} in editors 1 and 2, and Neovim quit the window of editor 2
     * ({@code <Cmd>q}): {@code wanted} is true for 2, which is the one to close.
     */
    public Optional<Showing<D, E>> editorShowing(DocumentBuffer buffer, Predicate<E> wanted) {
        for (Map.Entry<D, Entry<E>> e : documents.entrySet()) {
            Entry<E> entry = e.getValue();
            if (entry.buffer == buffer) {
                return Optional.of(new Showing<>(e.getKey(),
                        entry.editors.stream().filter(wanted).findFirst().orElseGet(() -> entry.editors.iterator().next())));
            }
        }
        return Optional.empty();
    }

    /**
     * Whether an editor other than {@code editor} shows {@code document}. Example: after
     * <em>Window → Editor → Clone</em> on {@code A.java} each of the two editors shares it; with one
     * editor, or for a document without a buffer, it is not shared.
     */
    public boolean isSharedWithAnotherEditor(D document, E editor) {
        Entry<E> entry = documents.get(document);
        return entry != null && entry.editors.stream().anyMatch(other -> !other.equals(editor));
    }

    /**
     * Moves {@code from}'s buffer and editors to {@code to}: an editor now shows the same file
     * through another document, and should keep its Neovim buffer (number, undo history, marks).
     * Example: a new file's editor, opened by location, is switched to the workspace file after
     * its first {@code :w}; Eclipse then reads the file into a new document with the same text.
     *
     * @return the buffer moved, or {@code null} when {@code from} has none (nothing is moved)
     * @throws IllegalStateException if {@code to} already has a buffer: two buffers cannot be merged
     */
    public DocumentBuffer move(D from, D to) {
        if (documents.containsKey(to)) {
            throw new IllegalStateException("The new document already has a buffer");
        }
        Entry<E> entry = documents.remove(from);
        if (entry == null) {
            return null;
        }
        documents.put(to, entry);
        return entry.buffer;
    }

    /**
     * The editors that show {@code document}, in the order they were opened; empty for a document
     * without a buffer. Example: {@code A.java} and its clone: both editors.
     */
    public List<E> editorsOf(D document) {
        Entry<E> entry = documents.get(document);
        return entry == null ? List.of() : List.copyOf(entry.editors);
    }

    /**
     * Forgets that {@code editor} shows {@code document} (it shows another one now: its file was
     * renamed, say), leaving its other documents alone, and returns the document's buffer if no
     * editor shows it any more, for the caller to close in Neovim; else {@code null}. Example: a
     * multi-page editor shows {@code MANIFEST.MF} and {@code plugin.xml}; its {@code plugin.xml}
     * page moving to a renamed file gives up only {@code plugin.xml}'s buffer.
     */
    public DocumentBuffer removeFrom(D document, E editor) {
        Entry<E> entry = documents.get(document);
        if (entry == null || !entry.editors.remove(editor) || !entry.editors.isEmpty()) {
            return null;
        }
        documents.remove(document);
        return entry.buffer;
    }

    /**
     * Forgets {@code editor} (it closed) and returns the buffers no editor shows any more, for the
     * caller to wipe in Neovim. An editor can be listed under more than one document when Eclipse
     * reused it for another file, so the result may hold several buffers; usually it holds one or none.
     */
    public List<DocumentBuffer> remove(E editor) {
        List<DocumentBuffer> unused = new ArrayList<>();
        documents.values().removeIf(entry -> {
            if (entry.editors.remove(editor) && entry.editors.isEmpty()) {
                unused.add(entry.buffer);
                return true;
            }
            return false;
        });
        return unused;
    }
}
