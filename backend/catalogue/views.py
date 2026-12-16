from catalogue import models, serializers, visibility
from django.shortcuts import get_object_or_404
from rest_framework.decorators import api_view
from rest_framework.exceptions import ValidationError
from rest_framework.generics import ListCreateAPIView, RetrieveAPIView
from rest_framework.response import Response


class SaveStateView(ListCreateAPIView):
    serializer_class = serializers.SaveStateSerializer

    def get_queryset(self):
        save_id = self.request.query_params.get("id")
        if not save_id:
            raise ValidationError({"detail": "Query parameter 'id' is required."})
        return models.SaveState.objects.filter(id=save_id)


@api_view(["POST"])
def check_restricted_layers(request):
    """Return a single boolean indicating whether any requested layer ID exists and is restricted for the caller."""
    layer_ids = request.data.get("layer_ids")
    if not isinstance(layer_ids, list) or not all(
        isinstance(x, int) and not isinstance(x, bool) for x in layer_ids
    ):
        raise ValidationError({"layer_ids": "Expected a list of integer layer IDs."})

    if not layer_ids:
        return Response({"any_restricted": False})

    roles = visibility.get_request_roles(request)
    permitted_ids = visibility.permitted_layers(roles).values_list("id", flat=True)
    any_restricted = (
        models.Layer.objects.filter(id__in=layer_ids)
        .exclude(id__in=permitted_ids)
        .exists()
    )
    return Response({"any_restricted": any_restricted})


# Not really catalogue views - are they better put somewhere else (e.g. sql app?)

class SquidleAnnotationsDataView(RetrieveAPIView):
    serializer_class = serializers.SquidleAnnotationsDataSerializer

    def get_object(self):
        # Validate required parameters
        required_params = ['network', 'highlights']
        missing_params = [param for param in required_params if param not in self.request.query_params]

        if missing_params:
            raise ValidationError({"detail": f"Missing required parameters: {', '.join(missing_params)}"})

        filters = {k: self.request.query_params[k] for k in self.request.query_params if k in ['network', 'park', 'depth_zone', 'highlights']}

        if 'park' not in filters:
            filters['park'] = None

        if 'depth_zone' not in filters:
            filters['depth_zone'] = None

        if filters['highlights'] in ['true', 'True']:
            filters['highlights'] = True
        elif filters['highlights'] in ['false', 'False']:
            filters['highlights'] = False
        else:
            raise ValidationError({"detail": f"Invalid value for highlights: {filters['highlights']}"})

        print(filters)
        return get_object_or_404(models.SquidleAnnotationsDataView, **filters)
