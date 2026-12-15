package com.cradleplatform.neptune.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.cradleplatform.neptune.database.daos.AssessmentDao
import com.cradleplatform.neptune.database.daos.FormClassificationDao
import com.cradleplatform.neptune.database.daos.FormResponseDao
import com.cradleplatform.neptune.database.daos.FormSubmissionV2Dao
import com.cradleplatform.neptune.database.daos.FormV2DraftDao
import com.cradleplatform.neptune.database.daos.FormTemplateV2Dao
import com.cradleplatform.neptune.database.daos.HealthFacilityDao
import com.cradleplatform.neptune.database.daos.PatientDao
import com.cradleplatform.neptune.database.daos.ReadingDao
import com.cradleplatform.neptune.database.daos.ReferralDao
import com.cradleplatform.neptune.database.daos.WorkflowInstanceDao
import com.cradleplatform.neptune.database.daos.WorkflowTemplateDao
import com.cradleplatform.neptune.database.views.LocalSearchPatient
import com.cradleplatform.neptune.model.Assessment
import com.cradleplatform.neptune.model.FormClassification
import com.cradleplatform.neptune.model.FormResponse
import com.cradleplatform.neptune.model.FormSubmissionV2Entity
import com.cradleplatform.neptune.model.FormV2Draft
import com.cradleplatform.neptune.model.FormTemplateV2Entity
import com.cradleplatform.neptune.model.HealthFacility
import com.cradleplatform.neptune.model.Patient
import com.cradleplatform.neptune.model.Reading
import com.cradleplatform.neptune.model.Referral
import com.cradleplatform.neptune.model.WorkflowInstance
import com.cradleplatform.neptune.model.WorkflowTemplate

const val CURRENT_DATABASE_VERSION = 12

/**
 * An interface for the local CRADLE database.
 *
 * About migrations: Although we want to prioritize the data that is on the server, we don't want
 * to fall back to a destructive migration in case the user has un-uploaded [Patient]s or [Reading]s
 *
 * TODO: Lower the version back to version 1 when the app is out of alpha testing. (Refer to issues ticket #28)
 */
@Database(
    entities = [
        Reading::class,
        Patient::class,
        HealthFacility::class,
        Referral::class,
        Assessment::class,
        FormClassification::class,
        FormResponse::class,
        FormSubmissionV2Entity::class,
        FormV2Draft::class,
        FormTemplateV2Entity::class,
        WorkflowInstance::class,
        WorkflowTemplate::class
    ],
    views = [LocalSearchPatient::class],
    version = CURRENT_DATABASE_VERSION,
    exportSchema = true
)
@TypeConverters(DatabaseTypeConverters::class)
abstract class CradleDatabase : RoomDatabase() {
    abstract fun readingDao(): ReadingDao
    abstract fun patientDao(): PatientDao
    abstract fun healthFacility(): HealthFacilityDao
    abstract fun referralDao(): ReferralDao
    abstract fun assessmentDao(): AssessmentDao
    abstract fun formClassificationDao(): FormClassificationDao
    abstract fun formResponseDao(): FormResponseDao
    abstract fun formSubmissionV2Dao(): FormSubmissionV2Dao
    abstract fun formV2DraftDao(): FormV2DraftDao
    abstract fun formTemplateV2Dao(): FormTemplateV2Dao
    abstract fun workflowInstanceDao(): WorkflowInstanceDao
    abstract fun workflowTemplateDao(): WorkflowTemplateDao

    companion object {
        private const val DATABASE_NAME = "room-readingDB"

        /**
         * Reference to hold the singleton. Marked with [Volatile] to prevent synchronization issues
         * from caching.
         *
         * ref: https://github.com/android/sunflower/blob/69472521b0e0dea9ffb41db223d6ee1cb27bd557/
         * app/src/main/java/com/google/samples/apps/sunflower/data/AppDatabase.kt#L41-L63
         */
        @Volatile
        private var instance: CradleDatabase? = null

        fun getInstance(context: Context): CradleDatabase =
            instance ?: synchronized(this) {
                instance ?: buildDatabase(context).also { instance = it }
            }

        // Suppress SpreadOperator, because ALL_MIGRATIONS is only used during migration and only
        // done on app startup, so the array copy risk is minimal here.
        @Suppress("SpreadOperator")
        private fun buildDatabase(context: Context) =
            Room.databaseBuilder(context, CradleDatabase::class.java, DATABASE_NAME)
                .addMigrations(*Migrations.ALL_MIGRATIONS)
                .fallbackToDestructiveMigrationOnDowngrade()
                .build()
    }
}

/**
 * Internal so that tests can access the [Migration] objects.
 * Suppress MagicNumber and NestedBlockDepth due to the migrations.
 */
@Suppress("MagicNumber", "NestedBlockDepth", "ObjectPropertyNaming")
internal object Migrations {
    val ALL_MIGRATIONS: Array<Migration> by lazy {
        arrayOf(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
            MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11,
            MIGRATION_11_12
        )
    }

    /**
     * Version 2:
     * Create Referral and Assessment table
     */
    private val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.apply {
                execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS Referral (
                        `id` TEXT NOT NULL, 
                        `comment` TEXT,
                        `healthFacilityName` TEXT NOT NULL, 
                        `dateReferred` INTEGER NOT NULL,
                        `userId` INTEGER,
                        `patientId` TEXT NOT NULL,
                        `actionTaken` TEXT,
                        `cancelReason` TEXT,
                        `notAttendReason` TEXT,
                        `isAssessed` INTEGER NOT NULL,
                        `isCancelled` INTEGER NOT NULL,
                        `notAttended` INTEGER NOT NULL,
                        `lastEdited` INTEGER NOT NULL,
                        `lastServerUpdate` INTEGER,
                        `isUploadedToServer` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`patientId`) REFERENCES `Patient`(`id`) 
                            ON UPDATE CASCADE ON DELETE CASCADE,
                        FOREIGN KEY(`healthFacilityName`) REFERENCES `HealthFacility`(`name`) 
                            ON UPDATE CASCADE ON DELETE CASCADE
                    )
                    """.trimIndent()
                )

                execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS Assessment (
                        `id` TEXT NOT NULL, 
                        `dateAssessed` INTEGER NOT NULL,
                        `healthcareWorkerId` INTEGER NOT NULL, 
                        `patientId` TEXT NOT NULL, 
                        `diagnosis` TEXT, 
                        `treatment` TEXT, 
                        `medicationPrescribed` TEXT, 
                        `specialInvestigations` TEXT, 
                        `followUpNeeded` INTEGER,
                        `followUpInstructions` TEXT, 
                        `lastEdited` INTEGER,
                        `lastServerUpdate` INTEGER,
                        `isUploadedToServer` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`patientId`) REFERENCES `Patient`(`id`) ON UPDATE CASCADE ON DELETE CASCADE
                    )
                    """.trimIndent()
                )

                execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_Referral_id` ON `Referral` (`id`)")
                execSQL("CREATE INDEX IF NOT EXISTS `index_Referral_patientId` ON `Referral` (`patientId`)")
                execSQL(
                    """
                    CREATE INDEX 
                    IF NOT EXISTS `index_Referral_healthFacilityName` 
                    ON `Referral` (`healthFacilityName`)
                    """.trimIndent()
                )
                execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_Assessment_id` ON `Assessment` (`id`)")
                execSQL("CREATE INDEX IF NOT EXISTS `index_Assessment_patientId` ON `Assessment` (`patientId`)")
            }
        }
    }

    /**
     * Version 3:
     * Create WorkflowInstance and WorkflowTemplate table
     */
    private val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.apply {
                execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS WorkflowInstance (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `patientId` TEXT,
                        `workflowTemplateId` TEXT,
                        `currentStepId` TEXT,
                        `startDate` INTEGER,
                        `completionDate` INTEGER,
                        `lastEdited` INTEGER,
                        `steps` TEXT NOT NULL,
                        `isUploadedToServer` INTEGER NOT NULL DEFAULT 1,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )

                execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS WorkflowTemplate (
                        `id` TEXT NOT NULL,
                        `name` TEXT,
                        `startingStepId` TEXT,
                        `lastEdited` INTEGER,
                        `steps` TEXT NOT NULL DEFAULT '[]',
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )

                execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS " +
                        "`index_WorkflowInstance_id` ON `WorkflowInstance` (`id`)"
                )
                execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_WorkflowInstance_patientId` ON `WorkflowInstance` (`patientId`)"
                )
            }
        }
    }

    /**
     * Version 4:
     * Add V2 drafts without changing any existing table or data. Drafts cascade with their patient
     * so existing patient deletion and logout cleanup cannot leave orphaned medical data.
     */
    private val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL(
                """
                CREATE TABLE IF NOT EXISTS FormV2Draft (
                    `patientId` TEXT NOT NULL,
                    `formTemplateId` TEXT NOT NULL,
                    `formTemplateVersion` INTEGER NOT NULL,
                    `formTemplate` TEXT NOT NULL,
                    `answers` TEXT NOT NULL,
                    `language` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`patientId`, `formTemplateId`),
                    FOREIGN KEY(`patientId`) REFERENCES `Patient`(`id`)
                        ON UPDATE CASCADE ON DELETE CASCADE
                )
                """.trimIndent()
            )
        }
    }

    /**
     * Version 5:
     * Store a client-generated submission ID with a V2 draft. Retrying the same draft can then
     * reuse the ID and let Platform detect a prior successful POST instead of creating a duplicate.
     */
    private val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL("ALTER TABLE FormV2Draft ADD COLUMN `submissionId` TEXT")
        }
    }

    /** Version 6: Cache full V2 templates without altering existing tables or drafts. */
    private val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL(
                """
                CREATE TABLE IF NOT EXISTS FormTemplateV2Entity (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `template` TEXT NOT NULL,
                    `availableForNewForms` INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }
    }

    /**
     * Version 7: Add the user-entered patient number, which is separate from the patient's ID.
     *
     * Patients created on the phone have the ID the user typed in as their ID, so it becomes their
     * patient number. Patients created on the web have a generated UUID as their ID and no
     * user-entered number, so their patient number is left empty. Their IDs are left as they are,
     * so that they still match the server.
     */
    private val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.apply {
                execSQL("ALTER TABLE Patient ADD COLUMN `patientNumber` TEXT")

                val hex = "[0-9a-fA-F]"
                val uuidPattern =
                    "${hex.repeat(8)}-${hex.repeat(4)}-${hex.repeat(4)}-${hex.repeat(4)}-${hex.repeat(12)}"
                execSQL("UPDATE Patient SET patientNumber = id WHERE id NOT GLOB ?", arrayOf(uuidPattern))

                // The patient list view now includes the patient number. Room checks that the
                // view's SQL is exactly the same as the SQL in LocalSearchPatient.
                execSQL("DROP VIEW IF EXISTS `LocalSearchPatient`")
                execSQL(
                    "CREATE VIEW `LocalSearchPatient` AS SELECT\n" +
                        "  p.name,\n" +
                        "  p.id,\n" +
                        "  p.patientNumber,\n" +
                        "  p.villageNumber,\n" +
                        "  r.bloodPressure as latestBloodPressure,\n" +
                        "  MAX(r.dateTaken) as latestReadingDate,\n" +
                        "  p.lastEdited,\n" +
                        "  r.referral,\n" +
                        "  r.dateRetestNeeded\n" +
                        "FROM\n" +
                        "  Patient as p\n" +
                        "  LEFT JOIN Reading AS r ON p.id = r.patientId\n" +
                        "GROUP BY \n" +
                        "  IFNULL(r.patientId, p.id)"
                )
            }
        }
    }

    /** Version 8: Cache submitted V2 forms separately from editable drafts and V1 responses. */
    private val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL(
                """
                CREATE TABLE IF NOT EXISTS FormSubmissionV2Entity (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `formTemplateId` TEXT NOT NULL,
                    `patientId` TEXT NOT NULL,
                    `userId` INTEGER NOT NULL,
                    `dateSubmitted` INTEGER NOT NULL,
                    `lastEdited` INTEGER NOT NULL,
                    `lang` TEXT NOT NULL,
                    `archived` INTEGER NOT NULL,
                    `name` TEXT,
                    `answers` TEXT NOT NULL,
                    FOREIGN KEY(`patientId`) REFERENCES `Patient`(`id`)
                        ON UPDATE CASCADE ON DELETE CASCADE
                )
                """.trimIndent()
            )
            database.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_FormSubmissionV2Entity_patientId` " +
                    "ON FormSubmissionV2Entity (`patientId`)"
            )
        }
    }

    private val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL("ALTER TABLE FormSubmissionV2Entity ADD COLUMN `revision` INTEGER")
        }
    }

    /** Version 10: Preserve the time zone used for retryable V2 date submissions. */
    private val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL("ALTER TABLE FormV2Draft ADD COLUMN `submissionTimeZoneId` TEXT")
        }
    }

    /** Version 11: Give each draft an independent ID, preserving its retry context and all answers. */
    private val MIGRATION_10_11 = object : Migration(10, 11) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL(
                """
                CREATE TABLE FormV2Draft_new (
                    `draftId` TEXT NOT NULL,
                    `patientId` TEXT NOT NULL,
                    `formTemplateId` TEXT NOT NULL,
                    `formTemplateVersion` INTEGER NOT NULL,
                    `formTemplate` TEXT NOT NULL,
                    `answers` TEXT NOT NULL,
                    `language` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    `submissionId` TEXT,
                    `submissionTimeZoneId` TEXT,
                    PRIMARY KEY(`draftId`),
                    FOREIGN KEY(`patientId`) REFERENCES `Patient`(`id`)
                        ON UPDATE CASCADE ON DELETE CASCADE
                )
                """.trimIndent()
            )
            // A random 128-bit local ID per row; submission IDs must remain unchanged for retries.
            database.execSQL(
                """
                INSERT INTO FormV2Draft_new (
                    draftId, patientId, formTemplateId, formTemplateVersion, formTemplate,
                    answers, language, createdAt, updatedAt, submissionId, submissionTimeZoneId
                )
                SELECT lower(hex(randomblob(16))), patientId, formTemplateId, formTemplateVersion,
                    formTemplate, answers, language, createdAt, updatedAt, submissionId, submissionTimeZoneId
                FROM FormV2Draft
                """.trimIndent()
            )
            database.execSQL("DROP TABLE FormV2Draft")
            database.execSQL("ALTER TABLE FormV2Draft_new RENAME TO FormV2Draft")
            database.execSQL(
                "CREATE INDEX `index_FormV2Draft_patientId_updatedAt` ON FormV2Draft (`patientId`, `updatedAt`)"
            )
        }
    }

    /**
     * Version 12: Track the server's lastEdited for readings so edits can be synced.
     * Uploaded readings have the same lastEdited as the server, so it is copied over.
     */
    private val MIGRATION_11_12 = object : Migration(11, 12) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL("ALTER TABLE Reading ADD COLUMN `lastServerUpdate` INTEGER")
            database.execSQL(
                "UPDATE Reading SET lastServerUpdate = lastEdited WHERE isUploadedToServer = 1"
            )
        }
    }
}
