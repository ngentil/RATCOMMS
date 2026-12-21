package app.ratcomms;

/**
 * Which product this app is. Ratcomms and Ratwire are built from the same code: this folder (src/product) is the only
 * part the Ratwire build leaves out and brings its own copy of (ngentil/RATWIRE). No Android here, so the PC tests use it.
 */
final class Product {
    private Product() {}

    static final String NAME = "Ratcomms";
    /** Vehicle jobs only: no gates, alarms, pumps, access cards or card readers. */
    static final boolean VEHICLES = false;
    /** The first open shows the Permissions page. */
    static final boolean ASK_FIRST = true;
    /** Must differ between products, or Android won't install both. The manifest has the same ones. */
    static final String SHARE = "app.ratcomms.share", TAG_MIME = "application/vnd.ratcomms.board";
    /** Where the encrypted backup goes: never the same file for two products. */
    static final String BACKUP_REPO = "ngentil/APPS", BACKUP_PATH = "data/ratcomms-backup.json", BACKUP_OLD_PATH = "data/retic-backup.json";
}
