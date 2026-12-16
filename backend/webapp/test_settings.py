# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
"""SQLite test settings for running `manage.py test` without a SQL Server instance.

Skips the `sql` app's T-SQL RunSQL migrations (stored procedures / user-defined types)
which are SQL Server-specific, while still running all Django ORM migrations for
`catalogue`, `auth`, `admin`, etc.
"""
from .settings import *  # noqa: F401,F403

MIGRATION_MODULES = {
    'sql': None,
}

CACHES = {
    'default': {
        'BACKEND': 'django.core.cache.backends.locmem.LocMemCache',
        'LOCATION': 'seamap-test-cache',
    }
}

# Keep test output readable by silencing per-query SQL debug logging.
LOGGING = {
    'version': 1,
    'disable_existing_loggers': True,
    'handlers': {
        'console': {
            'class': 'logging.StreamHandler',
        },
    },
    'root': {
        'handlers': ['console'],
        'level': 'WARNING',
    },
}
