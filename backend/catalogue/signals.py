# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from django.db.models.signals import m2m_changed, post_delete, post_save
from django.dispatch import receiver

from . import visibility
from .models import AccessRole, Layer, Persona

M2M_POST_ACTIONS = {'post_add', 'post_remove', 'post_clear'}


@receiver([post_save, post_delete], sender=Layer)
@receiver([post_save, post_delete], sender=Persona)
@receiver([post_save, post_delete], sender=AccessRole)
def bump_cache_on_model_change(**kwargs):
    visibility.bump_catalogue_cache_generation()


@receiver(m2m_changed, sender=Layer.allowed_roles.through)
@receiver(m2m_changed, sender=Persona.required_roles.through)
@receiver(m2m_changed, sender=Persona.layers.through)
@receiver(m2m_changed, sender=Persona.categories.through)
@receiver(m2m_changed, sender=Persona.excluded_layers.through)
def bump_cache_on_m2m_change(action, **kwargs):
    if action in M2M_POST_ACTIONS:
        visibility.bump_catalogue_cache_generation()
