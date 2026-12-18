"""Gives a user their own account in Gitea, and a personal access token for it, when their notebook starts, so that git works in the notebook and nowhere else.

Only where Gitea is not served outside the cluster and has no sign-in, see GITEA_ACCESS=token: the hub is the one that makes members' accounts and tokens, with the
admin's, which it has.  Per user: an account named after their email, a token of the repositories only, made again on every spawn so that it is not kept for ever, and
a Secret holding it, which the notebook pod has by reference, so that it is in no pod spec.  All of it converges, so it can be made again.
"""
import asyncio
import base64
import json
import os
import secrets
import urllib.error
import urllib.request

import afon_desktop

SECRET_PREFIX = 'gitea-token-'
SECRET_KEY = 'token'
TOKEN_NAME = 'afon-spawn'
SCOPES = ['write:repository']
TIMEOUT_SECONDS = 30


def enabled():
    """Whether the hub makes members' tokens: it is told where Gitea is, and given its admin, only where it is to."""
    return bool(os.environ.get('AFON_GITEA_URL'))


def _call(method, path, body=None):
    """Calls Gitea's API as its admin.

    :return: the status, and the JSON of the answer if there is any
    """
    admin = os.environ['AFON_GITEA_ADMIN_USER'] + ':' + os.environ['AFON_GITEA_ADMIN_PASSWORD']
    headers = {'Authorization': 'Basic ' + base64.b64encode(admin.encode()).decode(), 'Accept': 'application/json'}
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        headers['Content-Type'] = 'application/json'
    request = urllib.request.Request(os.environ['AFON_GITEA_URL'].rstrip('/') + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(request, timeout=TIMEOUT_SECONDS) as response:
            raw = response.read()
            return response.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        # what Gitea says, which a caller puts in its message: a bare status does not say why
        try:
            return e.code, json.loads(e.read())
        except ValueError:
            return e.code, None


PAGE_SIZE = 50


def login_of(email):
    """The login of the account that has the email, if Gitea has one: Gitea has an email once, so a member who has an account already, eg one that
    users.csv made, or a sign-in did, is given its token, and keeps their repositories.

    :return: the login, or None
    """
    page = 1
    while True:
        status, users = _call('GET', '/api/v1/admin/users?limit=%d&page=%d' % (PAGE_SIZE, page))
        if status != 200 or not isinstance(users, list):
            raise RuntimeError('Gitea did not list its users: HTTP %d' % status)
        if not users:
            return None
        for user in users:
            if (user.get('email') or '').lower() == email.lower():
                return user['login']
        page += 1


def _said(answer):
    """What Gitea said of a failure, for the message."""
    return (' ' + str(answer.get('message'))) if isinstance(answer, dict) and answer.get('message') else ''


def make_token(login, email):
    """Makes the user's account if Gitea has none, and a new token for it, in place of the last.

    :param login: the login to make the account with, if Gitea has no account with the email
    :return: the login of the account, and the token
    """
    existing = login_of(email)
    if existing:
        login = existing
    else:
        # a password that no one knows: the user signs in to nothing, and the admin's is what makes their token
        status, answer = _call('POST', '/api/v1/admin/users', {
            'username': login, 'email': email, 'password': secrets.token_urlsafe(32),
            'must_change_password': False, 'send_notify': False, 'visibility': 'private'})
        if status != 201:
            raise RuntimeError('Gitea did not make the account %s: HTTP %d%s' % (login, status, _said(answer)))
    status, answer = _call('DELETE', '/api/v1/users/%s/tokens/%s' % (login, TOKEN_NAME))
    if status not in (204, 404):
        raise RuntimeError('Gitea did not delete the last token of %s: HTTP %d%s' % (login, status, _said(answer)))
    status, made = _call('POST', '/api/v1/users/%s/tokens' % login, {'name': TOKEN_NAME, 'scopes': SCOPES})
    if status != 201 or not made or not made.get('sha1'):
        raise RuntimeError('Gitea did not make a token for %s: HTTP %d%s' % (login, status, _said(made)))
    return login, made['sha1']


async def provision(email, namespace):
    """Makes the user's account and token, and the Secret that holds it.

    :return: the user's login in Gitea, and the name of the Secret
    """
    from kubernetes_asyncio.client import ApiException
    from kubespawner.clients import shared_client

    slug = afon_desktop.slug(email)
    # the slug names the account if one is made, and the Secret, which removal finds by it: an account that has the email already keeps its own login
    login, token = await asyncio.to_thread(make_token, slug, email)
    api = shared_client('CoreV1Api')
    name = SECRET_PREFIX + slug
    secret = {'metadata': {'name': name}, 'stringData': {SECRET_KEY: token}}
    try:
        await api.create_namespaced_secret(namespace, secret)
    except ApiException as e:
        if e.status != 409:
            raise
        await api.delete_namespaced_secret(name, namespace)
        await api.create_namespaced_secret(namespace, secret)
    return login, name


def environment(login, secret_name):
    """What the notebook pod needs for git to use the token for Gitea, and for nothing else: the token by reference to its Secret, and a credential helper, set
    through git's environment, so that no file in the pod holds it."""
    url = os.environ['AFON_GITEA_URL'].rstrip('/')
    return {
        'GITEA_USER': login,
        'GITEA_TOKEN': {'valueFrom': {'secretKeyRef': {'name': secret_name, 'key': SECRET_KEY}}},
        'GIT_CONFIG_COUNT': '1',
        'GIT_CONFIG_KEY_0': 'credential.%s.helper' % url,
        # no braces: KubeSpawner puts every value of the environment through str.format, which takes them for fields.  Git adds its action, eg get, to the
        # command, which the last, ':', takes as an argument
        'GIT_CONFIG_VALUE_0': '!echo username=$GITEA_USER; echo password=$GITEA_TOKEN; :',
    }
