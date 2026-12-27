// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ContactEntity::class,
        AddressBookEntity::class,
        SystemContactMirrorEntity::class,
        SystemGroupMirrorEntity::class,
        SystemContactHiddenEntity::class,
        ContactConflictEntity::class,
        ContactBaseEntity::class,
        PendingDeleteEntity::class,
    ],
    version = 29,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun contactDao(): ContactDao
    abstract fun addressBookDao(): AddressBookDao
    abstract fun systemContactMirrorDao(): SystemContactMirrorDao
    abstract fun contactConflictDao(): ContactConflictDao

    companion object {
        /** Adds the table that maps contacts to their mirrored system raw contacts. */
        private val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `system_contact_mirror` (" +
                        "`contactId` TEXT NOT NULL, " +
                        "`rawContactId` INTEGER NOT NULL, " +
                        "`hash` TEXT NOT NULL, " +
                        "PRIMARY KEY(`contactId`))"
                )
            }
        }

        /**
         * Adds the per-book sharing flag (off by default) and the table that maps shared address
         * books to their system contact groups.
         */
        private val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `address_books` ADD COLUMN `shareWithSystem` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `system_group_mirror` (" +
                        "`bookHref` TEXT NOT NULL, " +
                        "`groupId` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "PRIMARY KEY(`bookHref`))"
                )
            }
        }

        /**
         * Generalizes the group mapping from address books only to address books and contact
         * categories: the key column is renamed and existing rows keep working under a `book:`
         * prefix.
         */
        private val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `system_group_mirror_new` (" +
                        "`groupKey` TEXT NOT NULL, " +
                        "`groupId` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "PRIMARY KEY(`groupKey`))"
                )
                db.execSQL(
                    "INSERT INTO `system_group_mirror_new` (`groupKey`, `groupId`, `title`) " +
                        "SELECT 'book:' || `bookHref`, `groupId`, `title` FROM `system_group_mirror`"
                )
                db.execSQL("DROP TABLE `system_group_mirror`")
                db.execSQL("ALTER TABLE `system_group_mirror_new` RENAME TO `system_group_mirror`")
            }
        }

        /**
         * Adds the per-book sharing level, replacing the single level that used to apply to every
         * shared book. Every book starts at the most private level.
         */
        private val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `address_books` ADD COLUMN `systemContactsLevel` TEXT NOT NULL DEFAULT 'CALLER_ID'"
                )
            }
        }

        /**
         * Keeps what was last written to each mirrored contact, so edits made in other apps can be
         * read back. Existing rows have none, and are rewritten on the next reconcile.
         */
        private val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `system_contact_mirror` ADD COLUMN `snapshot` TEXT")
                db.execSQL("UPDATE `system_contact_mirror` SET `hash` = ''")
            }
        }

        /** Adds the table of contacts hidden from the system contacts on this device. */
        private val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `system_contact_hidden` " +
                        "(`contactId` TEXT NOT NULL, PRIMARY KEY(`contactId`))"
                )
            }
        }

        /** Remembers whether the notice for a hidden contact has been dismissed. */
        private val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `system_contact_hidden` ADD COLUMN `noticeDismissed` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        /**
         * Adds offline-edit support: a flag marking a contact as saved locally while the server
         * couldn't be reached (or while pushing it hit a conflict), and the table recording what
         * the server's side of a conflict looked like.
         */
        private val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `contacts` ADD COLUMN `pendingSync` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `contact_conflicts` (" +
                        "`contactId` TEXT NOT NULL, " +
                        "`serverSnapshotJson` TEXT, " +
                        "`detectedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`contactId`))"
                )
            }
        }

        /** Adds the table holding what an unsent edit started from. */
        private val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `contact_bases` (" +
                        "`contactId` TEXT NOT NULL, " +
                        "`contactJson` TEXT NOT NULL, " +
                        "PRIMARY KEY(`contactId`))"
                )
            }
        }

        /** Adds the queue of deletes waiting to reach the server. */
        private val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pending_deletes` (" +
                        "`contactId` TEXT NOT NULL, " +
                        "`contactHref` TEXT NOT NULL, " +
                        "`etag` TEXT, " +
                        "`name` TEXT NOT NULL, " +
                        "`refused` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`contactId`))"
                )
            }
        }

        internal val MIGRATIONS = arrayOf(
            MIGRATION_19_20,
            MIGRATION_20_21,
            MIGRATION_21_22,
            MIGRATION_22_23,
            MIGRATION_23_24,
            MIGRATION_24_25,
            MIGRATION_25_26,
            MIGRATION_26_27,
            MIGRATION_27_28,
            MIGRATION_28_29
        )

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room
                    .databaseBuilder(
                        context.applicationContext,
                        AppDatabase::class.java,
                        "corvid_contacts_db"
                    )
                    .addMigrations(*MIGRATIONS)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
