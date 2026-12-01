#!/bin/sh
set -eu

# Replacing the Redis process closes every pre-cutover connection. Recreate the
# same ACL on every boot, including after restoration of an old Redis data volume.
: "${REDIS_PASSWORD_V2:?Set a fresh password for the version-v2 Redis user}"
umask 077
acl_file=$(mktemp /tmp/version-cache-acl.XXXXXX)
password_hash=$(printf '%s' "$REDIS_PASSWORD_V2" | sha256sum)
{
    printf '%s\n' 'user default off resetpass resetkeys resetchannels -@all'
    printf 'user version-v2 on #%s ~* &* +@all -@admin -@dangerous +info +client|setname\n' "${password_hash%% *}"
} > "$acl_file"
chown redis:redis "$acl_file"
unset REDIS_PASSWORD_V2 password_hash
exec /usr/local/bin/docker-entrypoint.sh redis-server /usr/local/etc/redis/redis.conf --aclfile "$acl_file"
