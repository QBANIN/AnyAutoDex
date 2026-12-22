package pl.qbanin.anyautodex;

import java.util.Objects;

/** What keeps the app off the screen: a short title and one sentence with the fix. */
public final class MirrorProblem {
    public final String title, text;

    public MirrorProblem(String title, String text) {
        this.title = title;
        this.text = text;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof MirrorProblem && ((MirrorProblem) o).title.equals(title)
                && Objects.equals(((MirrorProblem) o).text, text);
    }

    @Override
    public int hashCode() {
        return title.hashCode();
    }
}
