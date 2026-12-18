"""Makes a user's remote desktop when they first need it, from the hub's spawn hook, so that a user added to the TRE needs no redeploy.

Per user: a VNC password Secret, a VNC Service selecting their notebook pod, and a Guacamole connection to it, granted to them alone.
All of it is derived from their email, and made again on every spawn, so it converges.
"""
import asyncio
import base64
import hashlib
import hmac
import os
import re
import sys

SLUG_NAME_LENGTH = 40
SLUG_HASH_LENGTH = 6
VNC_PASSWORD_LENGTH = 8
USER_LABEL = 'guacamole-user'
SECRET_PREFIX = 'vnc-password-'


def slug(email):
    """The email as an RFC-1123 label: the name before the @, and the start of the hash of the whole email, which tells namesakes apart."""
    name = re.sub('[^a-z0-9]+', '-', email.split('@')[0].lower()).strip('-')[:SLUG_NAME_LENGTH].rstrip('-')
    return (name or 'user') + '-' + hashlib.sha256(email.encode()).hexdigest()[:SLUG_HASH_LENGTH]


def vnc_password(key, user_slug):
    """The user's own VNC password: an HMAC, so one user's cannot be worked out from another's.  VNC uses no more than 8 characters."""
    digest = hmac.new(key.encode(), ('vnc:' + user_slug).encode(), hashlib.sha256).digest()
    return base64.urlsafe_b64encode(digest).decode()[:VNC_PASSWORD_LENGTH]


def provision_connection(db, email, host, port, password):
    """Gives the user, by their email, the one connection to their own desktop.

    :param db: an open DB-API connection to Guacamole's database, which is committed, or rolled back on failure
    """
    name = 'vnc-' + email
    with db:
        with db.cursor() as cursor:
            cursor.execute("INSERT INTO guacamole_entity (name, type) VALUES (%s, 'USER') ON CONFLICT (type, name) DO NOTHING", (email,))
            cursor.execute("SELECT entity_id FROM guacamole_entity WHERE name = %s AND type = 'USER'", (email,))
            entity = cursor.fetchone()[0]
            cursor.execute("INSERT INTO guacamole_user (entity_id, password_hash, password_date) VALUES (%s, decode('00','hex'), now())"
                           " ON CONFLICT (entity_id) DO NOTHING", (entity,))
            cursor.execute("DELETE FROM guacamole_connection WHERE connection_name = %s", (name,))
            cursor.execute("INSERT INTO guacamole_connection (connection_name, protocol) VALUES (%s, 'vnc') RETURNING connection_id", (name,))
            connection = cursor.fetchone()[0]
            parameters = {'hostname': host, 'port': str(port), 'password': password, 'disable-copy': 'true', 'disable-paste': 'true'}
            for parameter, value in parameters.items():
                cursor.execute("INSERT INTO guacamole_connection_parameter (connection_id, parameter_name, parameter_value)"
                               " VALUES (%s, %s, %s)", (connection, parameter, value))
            cursor.execute("INSERT INTO guacamole_connection_permission (entity_id, connection_id, permission) VALUES (%s, %s, 'READ')",
                           (entity, connection))


def remove_connection(db, email):
    """Takes away the user's connection, and the user, from Guacamole."""
    with db:
        with db.cursor() as cursor:
            cursor.execute("DELETE FROM guacamole_connection WHERE connection_name = %s", ('vnc-' + email,))
            cursor.execute("DELETE FROM guacamole_entity WHERE name = %s AND type = 'USER'", (email,))


def users(db):
    """The users who have a desktop."""
    with db:
        with db.cursor() as cursor:
            cursor.execute("SELECT name FROM guacamole_entity WHERE type = 'USER'")
            return [row[0] for row in cursor.fetchall()]


def _in_database(action, *args):
    import psycopg2
    db = psycopg2.connect(host=os.environ['AFON_GUAC_DB_HOST'], port=os.environ['AFON_GUAC_DB_PORT'],
                          dbname=os.environ['AFON_GUAC_DB_NAME'], user=os.environ['AFON_GUAC_DB_USER'],
                          password=os.environ['AFON_GUAC_DB_PASSWORD'], connect_timeout=10)
    try:
        return action(db, *args)
    finally:
        db.close()


async def provision(email, namespace, user_label, secret_prefix, secret_key, vnc_port):
    """Makes the user's desktop.

    :return: the slug that their pod is to be labelled with, under user_label, for their Service to select it
    """
    from kubernetes_asyncio.client import ApiException
    from kubespawner.clients import shared_client

    user_slug = slug(email)
    password = vnc_password(os.environ['AFON_VNC_KEY'], user_slug)
    api = shared_client('CoreV1Api')

    secret_name = secret_prefix + user_slug
    secret = {'metadata': {'name': secret_name, 'labels': {user_label: user_slug}}, 'stringData': {secret_key: password}}
    try:
        await api.create_namespaced_secret(namespace, secret)
    except ApiException as e:
        if e.status != 409:
            raise
        # made again, as the key that the password is derived from may have changed
        await api.delete_namespaced_secret(secret_name, namespace)
        await api.create_namespaced_secret(namespace, secret)

    service_name = 'guac-vnc-' + user_slug
    service = {'metadata': {'name': service_name, 'labels': {user_label: user_slug}},
               'spec': {'type': 'ClusterIP', 'selector': {user_label: user_slug},
                        'ports': [{'name': 'vnc', 'port': vnc_port, 'targetPort': vnc_port, 'protocol': 'TCP'}]}}
    try:
        await api.create_namespaced_service(namespace, service)
    except ApiException as e:
        if e.status != 409:
            raise

    await asyncio.to_thread(_in_database, provision_connection, email, service_name, vnc_port, password)
    return user_slug


async def remove(email, namespace):
    """Ends a removed user's notebook server and takes away their desktop.  What is not there is left out, so it can be run again."""
    from kubernetes_asyncio.client import ApiClient, ApiException, CoreV1Api
    from kubernetes_asyncio.config import load_incluster_config

    user_slug = slug(email)
    load_incluster_config()
    async with ApiClient() as client:
        api = CoreV1Api(client)
        pods = await api.list_namespaced_pod(namespace, label_selector=USER_LABEL + '=' + user_slug)
        deletions = [(api.delete_namespaced_pod, pod.metadata.name) for pod in pods.items]
        deletions += [(api.delete_namespaced_service, 'guac-vnc-' + user_slug), (api.delete_namespaced_secret, SECRET_PREFIX + user_slug),
                      (api.delete_namespaced_secret, 'gitea-token-' + user_slug)]
        for delete, name in deletions:
            try:
                await delete(name, namespace)
            except ApiException as e:
                if e.status != 404:
                    raise
    _in_database(remove_connection, email)


async def prune(members, namespace):
    """Takes away the desktop of every user who is not a member, however they stopped being one.

    :return: how many were taken away
    """
    removed = [email for email in _in_database(users) if email not in members]
    for email in removed:
        await remove(email, namespace)
    return len(removed)


if __name__ == '__main__':
    if len(sys.argv) < 3 or sys.argv[1] != 'prune':
        sys.exit('usage: afon_desktop.py prune <member email>...')
    keep = {email.lower() for email in sys.argv[2:]}
    print(asyncio.run(prune(keep, os.environ.get('POD_NAMESPACE', 'default'))))
