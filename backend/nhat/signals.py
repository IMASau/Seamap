# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from django.db.models.signals import post_delete, post_save
from django.dispatch import receiver

from catalogue import visibility
from .models import HazardLayer, HazardLayerDataset


@receiver([post_save, post_delete], sender=HazardLayer)
@receiver([post_save, post_delete], sender=HazardLayerDataset)
def bump_nhat_layer_cache(**kwargs):
    visibility.bump_catalogue_cache_generation()
