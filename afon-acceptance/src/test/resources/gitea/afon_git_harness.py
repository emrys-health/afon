"""Runs the hub's afon_git module against a Gitea, as GiteaHubTokensSpec does, and prints what it checks: needs a Gitea at AFON_GITEA_URL with its admin, an account
will@emrys.health that has its own login, and git.  Makes tokens as the hub does and uses them as a notebook does."""
import os
import subprocess
import sys
import tempfile
import urllib.error
import urllib.request
import uuid

import afon_desktop
import afon_git


def check(condition, what):
    if not condition:
        print('FAILED ' + what)
        sys.exit(1)
    print('OK ' + what)


def status_of(url, token=None):
    request = urllib.request.Request(url, headers={'Authorization': 'token ' + token} if token else {})
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            return response.status
    except urllib.error.HTTPError as e:
        return e.code


def git(args, token, user, cwd):
    """Runs git as a notebook pod does: with the credential helper of afon_git.environment and the token in the environment, and nothing in the URL."""
    # without the git config of whoever runs this, eg a keychain helper, which offers the token that it last stored, a stale one, before the helper of the pod
    env = dict(os.environ, GIT_TERMINAL_PROMPT='0', GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull, GITEA_USER=user, GITEA_TOKEN=token)
    env.update({k: v for k, v in afon_git.environment(user, 'secret').items() if k.startswith('GIT_CONFIG')})
    result = subprocess.run(['git'] + args, cwd=cwd, env=env, capture_output=True, text=True)
    return result.returncode, result.stdout + result.stderr


def run_gitea():
    gitea = os.environ['AFON_GITEA_URL']
    # an account that Gitea has already with the email, as users.csv made, has the token, and no other is made
    login, token = afon_git.make_token(afon_desktop.slug('will@emrys.health'), 'will@emrys.health')
    check(login == 'will', 'an account that has the email is used, not another made')
    check(status_of(gitea + '/api/v1/users/' + afon_desktop.slug('will@emrys.health')) == 404, 'no second account is made for the email')
    check(len(token) == 40, 'the token is made')

    # one that has none is made, named by the slug
    other, other_token = afon_git.make_token(afon_desktop.slug('new.member@example.org'), 'new.member@example.org')
    check(other == afon_desktop.slug('new.member@example.org'), 'an account is made for a member that has none')

    # made again, the account is the same and the token is new, and the old one is refused
    again, replaced = afon_git.make_token(afon_desktop.slug('will@emrys.health'), 'will@emrys.health')
    check(again == login and replaced != token, 'the token is replaced')
    check(status_of(gitea + '/api/v1/repos/search', token) == 401, 'the old token is refused')

    # git, as a notebook runs it: a repository is made by pushing, and nothing but the helper gives the token
    with tempfile.TemporaryDirectory() as work:
        repo = gitea + '/' + login + '/pushed-' + uuid.uuid4().hex[:8] + '.git'
        check(git(['init', '-q', '-b', 'main', 'r'], replaced, login, work)[0] == 0, 'git init')
        clone = os.path.join(work, 'r')
        check(git(['-c', 'user.email=a@b.invalid', '-c', 'user.name=n', 'commit', '-q', '--allow-empty', '-m', 'x'], replaced, login, clone)[0] == 0, 'a commit')
        pushed = git(['push', repo, 'HEAD:main'], replaced, login, clone)
        check(pushed[0] == 0, 'a repository is made by pushing with the token of the hub: ' + pushed[1])
        check(git(['ls-remote', repo], replaced, login, work)[0] == 0, 'git reads it with the token')
        check(git(['ls-remote', repo], replaced + 'X', login, work)[0] != 0, 'git is refused with a wrong token')
    # what the token cannot do, which is why the smoke test makes a repository by pushing
    check(status_of(gitea + '/api/v1/user', replaced) == 403, 'the token is of the repositories only')


if __name__ == '__main__':
    run_gitea()
