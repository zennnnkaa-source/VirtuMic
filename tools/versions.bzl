"""Transport for the versions that MODULE.bazel owns.

MODULE.bazel cannot load a .bzl file, so it holds the version literals itself
and passes them into this extension. The extension writes them into
@versions//:versions.bzl, which BUILD files load. Every value in the generated
file is machine-written from the MODULE.bazel literal, so the version is
specified exactly once in the repository.
"""

def _versions_repo_impl(repository_ctx):
    version = repository_ctx.os.environ.get("VERSION", "0.0.0") or "0.0.0"
    core_dependency_version = repository_ctx.attr.core_dependency_version
    repository_ctx.file(
        "versions.bzl",
        "PUBLISHED_VERSION = \"%s\"\nCORE_DEPENDENCY_VERSION = \"%s\"" % (
            version,
            core_dependency_version,
        ),
    )
    repository_ctx.file("BUILD.bazel", "")

versions_repo = repository_rule(
    implementation = _versions_repo_impl,
    environ = [
        "VERSION",
    ],
    attrs = {
        "core_dependency_version": attr.string(mandatory = True),
    },
)

def _versions_extension_impl(module_ctx):
    core_dependency_version = ""
    for mod in module_ctx.modules:
        for tag in mod.tags.core_dependency_version:
            core_dependency_version = tag.version
    versions_repo(
        name = "versions",
        core_dependency_version = core_dependency_version,
    )

versions_extension = module_extension(
    implementation = _versions_extension_impl,
    tag_classes = {
        "core_dependency_version": tag_class(
            attrs = {
                "version": attr.string(mandatory = True),
            },
        ),
    },
)
