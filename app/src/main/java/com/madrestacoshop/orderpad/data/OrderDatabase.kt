package com.madrestacoshop.orderpad.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/** Schemas are exported to app/schemas. Upgrades need a tested migration; nothing is ever dropped. */
@Database(
    entities = [StationRow::class, DraftRow::class, MenuChoiceRow::class, TicketRow::class, AttemptRow::class],
    version = 1,
    exportSchema = true,
)
abstract class OrderDatabase : RoomDatabase() {
    abstract fun orderDao(): OrderDao

    companion object {
        const val NAME = "orders.db"

        fun open(context: Context, name: String = NAME): OrderDatabase =
            Room.databaseBuilder(context, OrderDatabase::class.java, name)
                // A rollback journal with full sync, so a committed order number
                // survives the battery dying, not only the app crashing.
                .setJournalMode(JournalMode.TRUNCATE)
                .build()
    }
}
