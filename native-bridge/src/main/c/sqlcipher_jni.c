#include <jni.h>
#include <stdint.h>
#include <string.h>
#include "sqlite3.h"

static void throw_sql_exception(JNIEnv *env, const char *message) {
    jclass ex = (*env)->FindClass(env, "java/sql/SQLException");
    if (ex == NULL) {
        return;
    }
    (*env)->ThrowNew(env, ex, message);
}

static sqlite3 *as_db(jlong handle) {
    return (sqlite3 *)(intptr_t)handle;
}

static sqlite3_stmt *as_stmt(jlong handle) {
    return (sqlite3_stmt *)(intptr_t)handle;
}

static void throw_db_error(JNIEnv *env, sqlite3 *db) {
    if (db == NULL) {
        throw_sql_exception(env, "SQLite operation failed");
        return;
    }
    throw_sql_exception(env, sqlite3_errmsg(db));
}

static void secure_zero(void *ptr, size_t len) {
    if (ptr == NULL || len == 0) {
        return;
    }

    volatile unsigned char *p = (volatile unsigned char *)ptr;
    while (len--) {
        *p++ = 0;
    }
}

static int apply_key_bytes(JNIEnv *env, sqlite3 *db, jbyteArray jkey, int is_rekey) {
    jsize len = jkey == NULL ? 0 : (*env)->GetArrayLength(env, jkey);
    if (len <= 0) {
        throw_sql_exception(env, "A nonempty passphrase is required");
        return SQLITE_MISUSE;
    }

    jbyte *bytes = (*env)->GetByteArrayElements(env, jkey, NULL);
    if (bytes == NULL) {
        throw_sql_exception(env, "Failed to access key bytes");
        return SQLITE_NOMEM;
    }

    int rc = is_rekey
        ? sqlite3_rekey(db, bytes, (int)len)
        : sqlite3_key(db, bytes, (int)len);

    secure_zero(bytes, (size_t)len);
    (*env)->ReleaseByteArrayElements(env, jkey, bytes, 0);

    if (rc != SQLITE_OK) {
        throw_sql_exception(env, sqlite3_errmsg(db));
    }

    return rc;
}

JNIEXPORT jlong JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_openUtf8(
    JNIEnv *env,
    jclass clazz,
    jbyteArray jpath
) {
    (void)clazz;
    if (jpath == NULL) {
        throw_sql_exception(env, "Database path cannot be null");
        return 0;
    }

    jsize length = (*env)->GetArrayLength(env, jpath);
    jbyte *path = (*env)->GetByteArrayElements(env, jpath, NULL);
    if (!path) return 0;
    if (length < 2 || path[length - 1] != 0 || memchr(path, 0, length - 1)) {
        (*env)->ReleaseByteArrayElements(env, jpath, path, JNI_ABORT);
        throw_sql_exception(env, "Invalid database path");
        return 0;
    }
    sqlite3 *db = NULL;
    int rc = sqlite3_open_v2(
        (const char *)path,
        &db,
        SQLITE_OPEN_READWRITE | SQLITE_OPEN_FULLMUTEX,
        NULL
    );
    (*env)->ReleaseByteArrayElements(env, jpath, path, JNI_ABORT);

    if (rc != SQLITE_OK) {
        const char *msg = db != NULL ? sqlite3_errmsg(db) : "sqlite3_open_v2 failed";
        throw_sql_exception(env, msg);
        if (db != NULL) {
            sqlite3_close_v2(db);
        }
        return 0;
    }

    return (jlong)(intptr_t)db;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_keyBytes(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jbyteArray jkey
) {
    (void)clazz;
    sqlite3 *db = as_db(handle);
    if (db == NULL) {
        throw_sql_exception(env, "Native DB handle is null");
        return SQLITE_MISUSE;
    }

    return apply_key_bytes(env, db, jkey, 0);
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_rekeyBytes(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jbyteArray jkey
) {
    (void)clazz;
    sqlite3 *db = as_db(handle);
    if (db == NULL) {
        throw_sql_exception(env, "Native DB handle is null");
        return SQLITE_MISUSE;
    }

    return apply_key_bytes(env, db, jkey, 1);
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_close(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void)env;
    (void)clazz;
    sqlite3 *db = as_db(handle);
    if (db == NULL) {
        return SQLITE_OK;
    }
    return sqlite3_close_v2(db);
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_exec(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jstring jsql
) {
    (void)clazz;
    sqlite3 *db = as_db(handle);
    if (db == NULL) {
        throw_sql_exception(env, "Native DB handle is null");
        return SQLITE_MISUSE;
    }

    const jchar *sql = (*env)->GetStringChars(env, jsql, NULL);
    if (!sql) return SQLITE_NOMEM;
    sqlite3_stmt *stmt = NULL;
    int rc = sqlite3_prepare16_v2(db, sql, (*env)->GetStringLength(env, jsql) * 2, &stmt, NULL);
    (*env)->ReleaseStringChars(env, jsql, sql);
    if (rc == SQLITE_OK && stmt) {
        while ((rc = sqlite3_step(stmt)) == SQLITE_ROW) {}
        rc = sqlite3_finalize(stmt);
    }
    if (rc != SQLITE_OK) throw_db_error(env, db);
    return rc;
}

JNIEXPORT jlong JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_prepare(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jstring jsql
) {
    (void)clazz;
    sqlite3 *db = as_db(handle);
    if (db == NULL) {
        throw_sql_exception(env, "Native DB handle is null");
        return 0;
    }

    const jchar *sql = (*env)->GetStringChars(env, jsql, NULL);
    if (!sql) return 0;
    const jchar *end = sql + (*env)->GetStringLength(env, jsql);
    const void *tail = NULL;
    sqlite3_stmt *stmt = NULL;
    int rc = sqlite3_prepare16_v2(db, sql, (int)((end - sql) * 2), &stmt, &tail);
    const jchar *rest = (const jchar *)tail;
    if (rc == SQLITE_OK && rest) {
        while (rest < end && (*rest == ' ' || *rest == '\r' || *rest == '\n' || *rest == '\t')) rest++;
    }
    int single = stmt && rest == end;
    (*env)->ReleaseStringChars(env, jsql, sql);
    if (rc != SQLITE_OK) {
        throw_sql_exception(env, sqlite3_errmsg(db));
        return 0;
    }
    if (!single) {
        sqlite3_finalize(stmt);
        throw_sql_exception(env, "Exactly one SQL statement is required");
        return 0;
    }

    return (jlong)(intptr_t)stmt;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_step(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return SQLITE_MISUSE;
    }

    int rc = sqlite3_step(stmt);
    if (rc != SQLITE_ROW && rc != SQLITE_DONE) {
        throw_sql_exception(env, sqlite3_errmsg(sqlite3_db_handle(stmt)));
        sqlite3_reset(stmt);
    }
    return rc;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_bindNull(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle,
    jint parameterIndex
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return SQLITE_MISUSE;
    }

    int rc = sqlite3_bind_null(stmt, parameterIndex);
    if (rc != SQLITE_OK) {
        throw_db_error(env, sqlite3_db_handle(stmt));
    }
    return rc;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_bindInt(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle,
    jint parameterIndex,
    jint value
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return SQLITE_MISUSE;
    }

    int rc = sqlite3_bind_int(stmt, parameterIndex, value);
    if (rc != SQLITE_OK) {
        throw_db_error(env, sqlite3_db_handle(stmt));
    }
    return rc;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_bindLong(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle,
    jint parameterIndex,
    jlong value
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return SQLITE_MISUSE;
    }

    int rc = sqlite3_bind_int64(stmt, parameterIndex, (sqlite3_int64)value);
    if (rc != SQLITE_OK) {
        throw_db_error(env, sqlite3_db_handle(stmt));
    }
    return rc;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_bindDouble(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle,
    jint parameterIndex,
    jdouble value
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return SQLITE_MISUSE;
    }

    int rc = sqlite3_bind_double(stmt, parameterIndex, value);
    if (rc != SQLITE_OK) {
        throw_db_error(env, sqlite3_db_handle(stmt));
    }
    return rc;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_bindText(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle,
    jint parameterIndex,
    jstring jvalue
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return SQLITE_MISUSE;
    }

    if (jvalue == NULL) {
        int rc_null = sqlite3_bind_null(stmt, parameterIndex);
        if (rc_null != SQLITE_OK) {
            throw_db_error(env, sqlite3_db_handle(stmt));
        }
        return rc_null;
    }

    const jchar *value = (*env)->GetStringChars(env, jvalue, NULL);
    if (!value) return SQLITE_NOMEM;
    int rc = sqlite3_bind_text16(stmt, parameterIndex, value, (*env)->GetStringLength(env, jvalue) * 2, SQLITE_TRANSIENT);
    (*env)->ReleaseStringChars(env, jvalue, value);

    if (rc != SQLITE_OK) {
        throw_db_error(env, sqlite3_db_handle(stmt));
    }
    return rc;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_bindBlob(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle,
    jint parameterIndex,
    jbyteArray jvalue
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return SQLITE_MISUSE;
    }

    if (jvalue == NULL) {
        int rc_null = sqlite3_bind_null(stmt, parameterIndex);
        if (rc_null != SQLITE_OK) {
            throw_db_error(env, sqlite3_db_handle(stmt));
        }
        return rc_null;
    }

    jsize len = (*env)->GetArrayLength(env, jvalue);
    jbyte *bytes = (*env)->GetByteArrayElements(env, jvalue, NULL);
    if (!bytes) return SQLITE_NOMEM;
    int rc = sqlite3_bind_blob(stmt, parameterIndex, bytes, (int)len, SQLITE_TRANSIENT);
    (*env)->ReleaseByteArrayElements(env, jvalue, bytes, JNI_ABORT);

    if (rc != SQLITE_OK) {
        throw_db_error(env, sqlite3_db_handle(stmt));
    }
    return rc;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_clearBindings(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return SQLITE_MISUSE;
    }

    int rc = sqlite3_clear_bindings(stmt);
    if (rc != SQLITE_OK) {
        throw_db_error(env, sqlite3_db_handle(stmt));
    }
    return rc;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_reset(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return SQLITE_MISUSE;
    }

    int rc = sqlite3_reset(stmt);
    if (rc != SQLITE_OK) {
        throw_db_error(env, sqlite3_db_handle(stmt));
    }
    return rc;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_changes(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void)env;
    (void)clazz;
    sqlite3 *db = as_db(handle);
    if (db == NULL) {
        return 0;
    }
    return sqlite3_changes(db);
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_lastErrorCode(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void)env;
    (void)clazz;
    sqlite3 *db = as_db(handle);
    if (db == NULL) {
        return SQLITE_MISUSE;
    }
    return sqlite3_extended_errcode(db);
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_columnCount(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle
) {
    (void)env;
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        return 0;
    }
    return sqlite3_column_count(stmt);
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_parameterCount(
    JNIEnv *env, jclass clazz, jlong handle) {
    return sqlite3_bind_parameter_count(as_stmt(handle));
}

JNIEXPORT jboolean JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_autoCommit(
    JNIEnv *env, jclass clazz, jlong handle) {
    return sqlite3_get_autocommit(as_db(handle)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_totalChanges(
    JNIEnv *env, jclass clazz, jlong handle) {
    return sqlite3_total_changes64(as_db(handle));
}

JNIEXPORT jlong JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_columnLong(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    return sqlite3_column_int64(as_stmt(handle), index);
}

JNIEXPORT jdouble JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_columnDouble(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    return sqlite3_column_double(as_stmt(handle), index);
}

static jstring metadata_string(JNIEnv *env, const jchar *text) {
    if (!text) return NULL;
    jsize len = 0;
    while (text[len]) len++;
    return (*env)->NewString(env, text, len);
}

JNIEXPORT jstring JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_columnName(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle,
    jint columnIndex
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return NULL;
    }

    return metadata_string(env, sqlite3_column_name16(stmt, columnIndex));
}

JNIEXPORT jstring JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_columnDeclType(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle,
    jint columnIndex
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return NULL;
    }

    return metadata_string(env, sqlite3_column_decltype16(stmt, columnIndex));
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_columnType(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle,
    jint columnIndex
) {
    (void)env;
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        return SQLITE_NULL;
    }
    return sqlite3_column_type(stmt, columnIndex);
}

JNIEXPORT jstring JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_columnText(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle,
    jint columnIndex
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return NULL;
    }

    const jchar *text = sqlite3_column_text16(stmt, columnIndex);
    if (text == NULL) {
        return NULL;
    }
    return (*env)->NewString(env, text, sqlite3_column_bytes16(stmt, columnIndex) / 2);
}

JNIEXPORT jbyteArray JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_columnBlob(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle,
    jint columnIndex
) {
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        throw_sql_exception(env, "Native statement handle is null");
        return NULL;
    }

    if (sqlite3_column_type(stmt, columnIndex) == SQLITE_NULL) {
        return NULL;
    }

    const void *blob = sqlite3_column_blob(stmt, columnIndex);
    int len = sqlite3_column_bytes(stmt, columnIndex);
    if (len == 0) return (*env)->NewByteArray(env, 0);
    if (blob == NULL || len < 0) {
        return NULL;
    }

    jbyteArray result = (*env)->NewByteArray(env, len);
    if (result == NULL) {
        return NULL;
    }

    (*env)->SetByteArrayRegion(env, result, 0, len, (const jbyte *)blob);
    return result;
}

JNIEXPORT jint JNICALL Java_io_github_s0d3s_sqlcipher_1multiplatform_1jdbc_NativeBridge_finalizeStmt(
    JNIEnv *env,
    jclass clazz,
    jlong statementHandle
) {
    (void)env;
    (void)clazz;
    sqlite3_stmt *stmt = as_stmt(statementHandle);
    if (stmt == NULL) {
        return SQLITE_OK;
    }
    int rc = sqlite3_finalize(stmt);
    if (rc != SQLITE_OK) throw_sql_exception(env, sqlite3_errstr(rc));
    return rc;
}
