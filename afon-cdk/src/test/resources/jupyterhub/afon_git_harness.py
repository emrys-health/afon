"""Runs the hub's afon_git module as the hub does, for GiteaHubTokensTest, which prints what this prints: the environment that the module gives a pod
survives KubeSpawner, which puts every value of it through str.format."""
import os
import sys

import afon_git


def check(condition, what):
    if not condition:
        print('FAILED ' + what)
        sys.exit(1)
    print('OK ' + what)


def expand_all(value):
    """What KubeSpawner does to the environment of a pod: a string is formatted with the properties of the user, a dict or list is expanded in turn."""
    if isinstance(value, str):
        return value.format(username='will', userid=1, servername='', unescaped_username='will', unescaped_servername='')
    if isinstance(value, dict):
        return {k: expand_all(v) for k, v in value.items()}
    if isinstance(value, list):
        return [expand_all(v) for v in value]
    return value


if __name__ == '__main__':
    environment = afon_git.environment('will', 'gitea-token-will')
    check(expand_all(environment) == environment, 'the environment of a pod survives the formatting of KubeSpawner')
    check('credential.%s.helper' % os.environ['AFON_GITEA_URL'] in environment.values(), 'the credential helper is for Gitea alone')
