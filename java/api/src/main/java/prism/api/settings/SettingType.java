package prism.api.settings;

/** What kind of control a setting is shown as. */
public enum SettingType {
    /** On or off. Value: Boolean. */
    TOGGLE,
    /** A number between min and max, in steps. Value: Integer or Double. */
    SLIDER,
    /** One of a fixed list. Value: String or an enum constant. */
    CHOICE,
    /** Free text. Value: String. */
    TEXT,
    /** A key on the keyboard (LWJGL key code, 0 = none). Value: Integer. */
    KEY,
    /** A colour, 0xAARRGGBB. Value: Integer. */
    COLOR,
    /** Runs an action when pressed. Has no value. */
    BUTTON,
    /** Several of a fixed list, in the order they were picked (e.g. columns). Value: List of String. */
    PICKS,
    /** Tab list columns: picks shown as an example tab list to drag around. Value: List of String. */
    COLUMNS,
    /** A web source's on switch and key box: the same ones as on Sources and keys. Has no value. */
    SOURCE,
    /**
     * The player's own web sources: a box to paste a URL into, and a source row (with a Remove
     * button) for each one added. Value: List of String, the URLs.
     */
    SOURCES;

    /** Buttons and sources hold nothing to save. */
    public boolean valueless() { return this == BUTTON || this == SOURCE; }
}
