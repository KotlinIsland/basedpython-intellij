package dev.basedpython.pycharm.project

import dev.basedpython.pycharm.util.BasedPythonBundle
import org.jetbrains.annotations.Nls
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom

/**
 * A django project, as `django-admin startproject` writes one, laid over the library `by init` wrote
 * ([ByProjectInit.Template.DJANGO]), and the files of a new app in one, as `manage.py startapp` writes
 * them.
 *
 * The project's settings package is the package `by init` made, in its `src` layout, and `manage.py`
 * is at the project's root, where `by run manage` runs it and the checker reads the settings module it
 * names. `django` is added to the project's dependencies and `django-stubs` to its development ones:
 * without the stubs `by` reads django's unannotated source and reports correct code — a model has no
 * `objects`, `IntegerField(default=0)` is refused — and `by repl` refuses what `by check` reports.
 *
 * Written here rather than by running django's commands: a new project has no environment to run
 * them in yet, and an app made by `by run manage startapp` is written into the tree `by run` stages
 * the program in, not the project's. Both are `.py`, as django's are: django finds an app's
 * `models.py` and `admin.py` by importing them, which a `.by` module answers only under `by run`.
 *
 * Every file passes `buff check` and `buff format --check` as written — consecutive assignments
 * aligned, as `buff` aligns them; `by check`, with a model queried through its manager added to an
 * app; and django's own `manage.py check` with the app installed. `BasedPythonProjectScaffoldLiveTest`
 * runs all four.
 */
internal object ByDjangoScaffold {

    /**
     * Lays the django project over the one `by init` wrote at [root], its settings package in
     * [packageDirectory]. A file already there is left as it is. Says why where the `pyproject.toml`
     * is not the one `by init` writes, which the dependencies are added to, and writes nothing then.
     */
    fun layOver(root: Path, packageDirectory: Path, secretKey: String = secretKey()): @Nls String? {
        val pyproject = root.resolve("pyproject.toml")
        val withDjango = Files.readString(pyproject).let(::withDjango)
            ?: return BasedPythonBundle.message("wizard.django.pyproject", pyproject.toString())
        Files.writeString(pyproject, withDjango)
        val pkg = packageDirectory.fileName.toString()
        writeNew(root.resolve("manage.py"), manage(pkg))?.toFile()?.setExecutable(true, false)
        writeNew(packageDirectory.resolve("settings.py"), settings(pkg, secretKey, root.relativize(packageDirectory).nameCount))
        writeNew(packageDirectory.resolve("urls.py"), urls())
        writeNew(packageDirectory.resolve("asgi.py"), server(pkg, "asgi", "ASGI", "get_asgi_application"))
        writeNew(packageDirectory.resolve("wsgi.py"), server(pkg, "wsgi", "WSGI", "get_wsgi_application"))
        ignore(root.resolve(".gitignore"))
        return null
    }

    /**
     * [pyproject] with `django` among its dependencies and `django-stubs` among its development
     * ones, or `null` where it is not the file `by init` writes: one `dependencies = []` and no
     * `[dependency-groups]`. Text, not TOML: PyCharm's dialog calls its generator where a write
     * action is refused, and the file is `by`'s, written a moment before.
     */
    fun withDjango(pyproject: String): String? {
        val dependencies = Regex("""(?m)^dependencies = \[]$""")
        if (dependencies.findAll(pyproject).count() != 1) return null
        if (Regex("""(?m)^\[dependency-groups]""").containsMatchIn(pyproject)) return null
        return pyproject.replace(dependencies, "dependencies = [\"django>=5.2\"]").trimEnd('\n') +
            "\n\n[dependency-groups]\ndev = [\"django-stubs\"]\n"
    }

    /** Writes [content] to [file] where nothing is there yet; the file written, or `null`. */
    private fun writeNew(file: Path, content: String): Path? {
        if (Files.exists(file)) return null
        Files.createDirectories(file.parent)
        return Files.writeString(file, content)
    }

    /** django's own files kept out of git: the database `settings.py` names, and collected and uploaded files. */
    private fun ignore(gitignore: Path) {
        val lines = if (Files.exists(gitignore)) Files.readAllLines(gitignore) else emptyList()
        val missing = IGNORED.filter { it !in lines }
        if (missing.isEmpty()) return
        val before = lines.joinToString("\n").trimEnd()
        Files.writeString(gitignore, (if (before.isEmpty()) "" else "$before\n\n") + "# django\n" + missing.joinToString("\n") + "\n")
    }

    private val IGNORED = listOf("db.sqlite3", "/static/", "/media/")

    /**
     * A new app named [name], as `manage.py startapp` writes one, by path relative to the directory
     * it is made in.
     */
    fun appFiles(name: String): Map<String, String> {
        val config = name.split('_').joinToString("") { part -> part.replaceFirstChar(Char::uppercaseChar) } + "Config"
        return linkedMapOf(
            "$name/__init__.py" to "",
            "$name/apps.py" to """
from django.apps import AppConfig


class $config(AppConfig):
    default_auto_field = "django.db.models.BigAutoField"
    name               = "$name"
""".trimStart(),
            "$name/models.py" to "from django.db import models  # noqa: F401\n\n# Create your models here.\n",
            "$name/admin.py" to "from django.contrib import admin  # noqa: F401\n\n# Register your models here.\n",
            "$name/views.py" to "from django.shortcuts import render  # noqa: F401\n\n# Create your views here.\n",
            "$name/tests.py" to "from django.test import TestCase  # noqa: F401\n\n# Create your tests here.\n",
            "$name/migrations/__init__.py" to "",
        )
    }

    /**
     * Whether [name] can name an app: a python identifier that is not a keyword. `startapp` also
     * refuses the name of a module the environment can import, which only the environment can say,
     * so a name that shadows one is let through here.
     */
    fun isAppName(name: String): Boolean = Regex("[A-Za-z_][A-Za-z0-9_]*").matches(name) && name !in KEYWORDS

    private val KEYWORDS = setOf(
        "False", "None", "True", "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del",
        "elif", "else", "except", "finally", "for", "from", "global", "if", "import", "in", "is", "lambda", "nonlocal",
        "not", "or", "pass", "raise", "return", "try", "while", "with", "yield",
    )

    /** As django's `get_random_secret_key`: fifty characters of its alphabet, marked insecure as `startproject` marks it. */
    private fun secretKey(): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789!@#%^&*(-_=+)"
        val random = SecureRandom()
        return "django-insecure-" + (1..50).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
    }

    private fun manage(pkg: String) = """
#!/usr/bin/env python
""${'"'}Django's command-line utility for administrative tasks.""${'"'}

import os
import sys


def main():
    ""${'"'}Run administrative tasks.""${'"'}
    os.environ.setdefault("DJANGO_SETTINGS_MODULE", "$pkg.settings")
    from django.core.management import execute_from_command_line

    execute_from_command_line(sys.argv)


if __name__ == "__main__":
    main()
""".trimStart()

    /** [depth]: how far below the project's root the settings package is, `src/site` 2. */
    private fun settings(pkg: String, secretKey: String, depth: Int) = """
""${'"'}Django settings for $pkg.""${'"'}

from pathlib import Path

BASE_DIR = Path(__file__).resolve().parents[$depth]

# SECURITY WARNING: keep the secret key used in production secret!
SECRET_KEY = ${quote(secretKey)}

# SECURITY WARNING: don't run with debug turned on in production!
DEBUG = True

ALLOWED_HOSTS: list[str] = []

INSTALLED_APPS = [
    "django.contrib.admin",
    "django.contrib.auth",
    "django.contrib.contenttypes",
    "django.contrib.sessions",
    "django.contrib.messages",
    "django.contrib.staticfiles",
]

MIDDLEWARE = [
    "django.middleware.security.SecurityMiddleware",
    "django.contrib.sessions.middleware.SessionMiddleware",
    "django.middleware.common.CommonMiddleware",
    "django.middleware.csrf.CsrfViewMiddleware",
    "django.contrib.auth.middleware.AuthenticationMiddleware",
    "django.contrib.messages.middleware.MessageMiddleware",
    "django.middleware.clickjacking.XFrameOptionsMiddleware",
]

ROOT_URLCONF = "$pkg.urls"

TEMPLATES = [
    {
        "BACKEND": "django.template.backends.django.DjangoTemplates",
        "DIRS": [BASE_DIR / "templates"],
        "APP_DIRS": True,
        "OPTIONS": {
            "context_processors": [
                "django.template.context_processors.request",
                "django.contrib.auth.context_processors.auth",
                "django.contrib.messages.context_processors.messages",
            ],
        },
    },
]

WSGI_APPLICATION = "$pkg.wsgi.application"

DATABASES = {
    "default": {
        "ENGINE": "django.db.backends.sqlite3",
        "NAME": BASE_DIR / "db.sqlite3",
    }
}

_VALIDATION              = "django.contrib.auth.password_validation"
AUTH_PASSWORD_VALIDATORS = [
    {"NAME": f"{_VALIDATION}.UserAttributeSimilarityValidator"},
    {"NAME": f"{_VALIDATION}.MinimumLengthValidator"},
    {"NAME": f"{_VALIDATION}.CommonPasswordValidator"},
    {"NAME": f"{_VALIDATION}.NumericPasswordValidator"},
]

LANGUAGE_CODE = "en-us"
TIME_ZONE     = "UTC"
USE_I18N      = True
USE_TZ        = True

STATIC_URL = "static/"

DEFAULT_AUTO_FIELD = "django.db.models.BigAutoField"
""".trimStart()

    private fun urls() = """
from django.contrib import admin
from django.urls import path

urlpatterns = [
    path("admin/", admin.site.urls),
]
""".trimStart()

    private fun server(pkg: String, module: String, kind: String, factory: String) = """
""${'"'}$kind config for $pkg, exposing the $kind callable as `application`.""${'"'}

import os

from django.core.$module import $factory

os.environ.setdefault("DJANGO_SETTINGS_MODULE", "$pkg.settings")

application = $factory()
""".trimStart()

    /** [text] as a python string literal: double quotes, `\` and `"` escaped. */
    private fun quote(text: String): String = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
