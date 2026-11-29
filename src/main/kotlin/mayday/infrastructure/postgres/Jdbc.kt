package mayday.infrastructure.postgres

import java.sql.Connection
import java.sql.SQLException
import javax.sql.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mayday.shared.domain.model.Unavailable
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.RecoverableDataAccessException
import org.springframework.dao.TransientDataAccessException
import org.springframework.jdbc.support.SQLErrorCodeSQLExceptionTranslator

private val translator = SQLErrorCodeSQLExceptionTranslator("PostgreSQL")

/**
 * Borrows a connection on the IO dispatcher. A borrow is short: [f] runs the statements and copies the raw values.
 * No free connection, a lost connection, a timeout, a lock timeout or a server shutdown is [Unavailable]: the caller can retry.
 * Other SQL errors stay as they are.
 */
suspend fun <T> DataSource.withConnection(f: (Connection) -> T): T = withContext(Dispatchers.IO) {
    try {
        connection.use(f)
    } catch (e: SQLException) {
        throw if (transient(e)) Unavailable("The database is busy. Try again.") else e
    }
}

private fun transient(e: SQLException) = when (translator.translate("jdbc", null, e)) {
    is TransientDataAccessException, is RecoverableDataAccessException, is DataAccessResourceFailureException -> true
    else -> false
}
