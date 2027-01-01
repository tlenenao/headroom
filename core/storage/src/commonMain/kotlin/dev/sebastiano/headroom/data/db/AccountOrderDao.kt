package dev.sebastiano.headroom.data.db

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction

/** Where each account sits in the user's list: adding accounts at the end, and reordering. */
@Dao
public interface AccountOrderDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    public suspend fun insertAccount(account: AccountEntity)

    @Query("SELECT COALESCE(MAX(position) + 1, 0) FROM accounts")
    public suspend fun nextPosition(): Int

    @Query("SELECT id FROM accounts ORDER BY position, rowid")
    public suspend fun orderedIds(): List<String>

    @Query("SELECT * FROM accounts WHERE id = :id")
    public suspend fun account(id: String): AccountEntity?

    @Query("SELECT * FROM accounts WHERE provider = :provider ORDER BY position, rowid")
    public fun accountsForProvider(provider: String): kotlinx.coroutines.flow.Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE provider = :provider ORDER BY isDefault DESC, position, rowid LIMIT 1")
    public suspend fun preferredAccount(provider: String): AccountEntity?

    @Query("SELECT * FROM accounts WHERE provider = :provider AND isEnabled = 1 ORDER BY isDefault DESC, position, rowid LIMIT 1")
    public suspend fun preferredEnabled(provider: String): AccountEntity?

    @Query("UPDATE accounts SET isEnabled = :enabled WHERE id = :id")
    public suspend fun updateEnabled(id: String, enabled: Boolean): Int

    @Query("UPDATE accounts SET isDefault = 0 WHERE provider = :provider")
    public suspend fun clearDefault(provider: String)

    @Query("UPDATE accounts SET isDefault = 1 WHERE id = :id AND provider = :provider AND isEnabled = 1")
    public suspend fun markDefault(id: String, provider: String): Int

    @Query("UPDATE accounts SET position = :position WHERE id = :id")
    public suspend fun setPosition(id: String, position: Int)

    @Transaction
    public suspend fun setDefault(provider: String, accountId: String?) {
        if (accountId != null) {
            val target = account(accountId)
            require(target != null && target.provider == provider && target.isEnabled) {
                "Default account must exist, belong to the provider, and be enabled"
            }
        }
        clearDefault(provider)
        if (accountId != null) check(markDefault(accountId, provider) == 1)
    }

    /** Adds the account at the end of the list, unless it is already there. */
    @Transaction
    public suspend fun insertAccountLast(account: AccountEntity) {
        insertAccount(account.copy(position = nextPosition()))
    }

    /**
     * Puts the accounts in [orderedIds] first, in that order. Accounts it does not list, such as
     * one added meanwhile, follow in their current order. Ids of unknown accounts are ignored.
     */
    @Transaction
    public suspend fun reorderAccounts(orderedIds: List<String>) {
        val current = orderedIds()
        val listed = orderedIds.distinct().filter { it in current }
        (listed + (current - listed.toSet())).forEachIndexed { position, id ->
            setPosition(id, position)
        }
    }
}
