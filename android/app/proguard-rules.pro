# Reglas de ProGuard/R8 propias del proyecto.
#
# No hace falta conservar clases del paquete: la app no usa reflexión ni serialización por nombre,
# y AGP ya conserva las clases declaradas en el AndroidManifest (por ejemplo, MainActivity).
# Si en el futuro se agrega algo que dependa de nombres de clase, conserva solo esas clases.
