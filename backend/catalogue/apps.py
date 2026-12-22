from django.apps import AppConfig

class CatalogueConfig(AppConfig):
    name = "catalogue"
    # Existing SQL Server tables in testing/staging/prod use 32-bit INT primary keys
    # (migrations 0031/0032 were --faked over manual INT DDL in database/Tables/).
    default_auto_field = "django.db.models.AutoField"

    def ready(self):
        import catalogue.signals # pylint: disable=import-outside-toplevel, unused-import
