package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.BuildConfiguration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Signal-based detector for Python applications (FastAPI, Django, Flask, Python).
 */
public class PythonProjectDetector implements ProjectTypeDetector {

    @Override
    public String stackName() {
        return "Python";
    }

    @Override
    public Optional<StackDetection> detect(RepositoryIndex.AppView view) {
        List<AnalysisSignal> signals = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        int score = 0;
        String buildTool = "pip";
        String manifestContent = "";

        // 1. Config / Manifest signal (+40 max)
        if (view.hasFile("pyproject.toml")) {
            buildTool = view.hasFile("poetry.lock") ? "poetry" : "pip";
            manifestContent = view.readAppFile("pyproject.toml").orElse("");
            if (manifestContent.contains("[tool.poetry]")) {
                buildTool = "poetry";
            }
            signals.add(new AnalysisSignal("CONFIG", "python_pyproject", view.toRepoPath("pyproject.toml"), 40,
                    "Found pyproject.toml"));
            score += 40;
        } else if (view.hasFile("requirements.txt")) {
            buildTool = "pip";
            manifestContent = view.readAppFile("requirements.txt").orElse("");
            signals.add(new AnalysisSignal("CONFIG", "python_requirements", view.toRepoPath("requirements.txt"), 40,
                    "Found requirements.txt"));
            score += 40;
        } else if (view.hasFile("Pipfile")) {
            buildTool = "pipenv";
            manifestContent = view.readAppFile("Pipfile").orElse("");
            signals.add(new AnalysisSignal("CONFIG", "python_pipfile", view.toRepoPath("Pipfile"), 40,
                    "Found Pipfile"));
            score += 40;
        } else if (view.hasFile("setup.py")) {
            buildTool = "pip";
            manifestContent = view.readAppFile("setup.py").orElse("");
            signals.add(new AnalysisSignal("CONFIG", "python_setup", view.toRepoPath("setup.py"), 40,
                    "Found setup.py"));
            score += 40;
        }

        // 2. Structure / source files (+20 max)
        List<String> pyFiles = view.filesWithExtension(".py");
        boolean hasLayout = view.repoRelativeFiles().stream()
                .map(view::toAppRelativePath)
                .anyMatch(p -> p.startsWith("app/") || p.startsWith("src/"));
        if (hasLayout || !pyFiles.isEmpty()) {
            String evidence = !pyFiles.isEmpty() ? pyFiles.get(0) : view.toRepoPath("app");
            signals.add(new AnalysisSignal("STRUCTURE", "python_source_tree", evidence, 20,
                    "Found " + pyFiles.size() + " Python source file(s)"));
            score += 20;
        }

        // 3. Entry point / framework detection (+40 max)
        String framework = null;
        String entryEvidence = null;
        String entryModule = null;

        if (view.hasFile("manage.py")) {
            framework = "Django";
            entryEvidence = view.toRepoPath("manage.py");
            entryModule = findDjangoWsgiModule(view);
        }

        int inspected = 0;
        for (String pyFile : pyFiles) {
            if (inspected++ >= 60) {
                break;
            }
            String content = view.readRepoFile(pyFile).orElse("");
            if (content.contains("FastAPI(") || content.contains("from fastapi import")) {
                framework = "FastAPI";
                entryEvidence = pyFile;
                entryModule = toPythonModule(view.toAppRelativePath(pyFile)) + ":app";
                break;
            }
            if (framework == null && (content.contains("Flask(") || content.contains("from flask import"))) {
                framework = "Flask";
                entryEvidence = pyFile;
                entryModule = toPythonModule(view.toAppRelativePath(pyFile)) + ":app";
            }
        }

        if (entryEvidence != null) {
            signals.add(new AnalysisSignal("ENTRY_POINT", "python_entrypoint", entryEvidence, 40,
                    "Detected " + framework + " entry point"));
            score += 40;
        }

        if (score == 0) {
            return Optional.empty();
        }

        if (framework == null) {
            String lower = manifestContent.toLowerCase();
            if (lower.contains("fastapi")) framework = "FastAPI";
            else if (lower.contains("django")) framework = "Django";
            else if (lower.contains("flask")) framework = "Flask";
            else framework = "Python";
        }

        int port = "Flask".equals(framework) ? 5000 : 8000;
        String runtimeVersion = "3.12";
        warnings.add("Using default Python " + runtimeVersion + " runtime and port " + port);

        BuildConfiguration buildConfig = buildConfiguration(buildTool, framework, runtimeVersion, port, entryModule);
        boolean deployable = entryEvidence != null;

        return Optional.of(new StackDetection(
                view.appRoot(),
                "Python",
                framework,
                runtimeVersion,
                buildTool,
                port,
                score,
                deployable,
                buildConfig,
                signals,
                warnings
        ));
    }

    private BuildConfiguration buildConfiguration(String buildTool,
                                                  String framework,
                                                  String pythonVersion,
                                                  int port,
                                                  String entryModule) {
        String installCmd = switch (buildTool) {
            case "poetry" -> "pip install --no-cache-dir poetry && poetry config virtualenvs.create false && poetry install --no-dev";
            case "pipenv" -> "pip install --no-cache-dir pipenv && pipenv install --system --deploy";
            default -> "pip install --no-cache-dir -r requirements.txt";
        };

        String runCmd;
        if ("FastAPI".equals(framework) && entryModule != null) {
            runCmd = "uvicorn " + entryModule + " --host 0.0.0.0 --port " + port;
        } else if ("Django".equals(framework) && entryModule != null) {
            runCmd = "gunicorn " + entryModule + " --bind 0.0.0.0:" + port;
        } else if ("Flask".equals(framework) && entryModule != null) {
            runCmd = "gunicorn " + entryModule + " --bind 0.0.0.0:" + port;
        } else {
            return null;
        }

        return new BuildConfiguration(
                "python:" + pythonVersion + "-slim",
                installCmd,
                runCmd,
                port,
                Map.of("PYTHON_VERSION", pythonVersion)
        );
    }

    private String findDjangoWsgiModule(RepositoryIndex.AppView view) {
        for (String f : view.repoRelativeFiles()) {
            String rel = view.toAppRelativePath(f);
            if (rel.endsWith("/wsgi.py") || "wsgi.py".equals(rel)) {
                return toPythonModule(rel) + ":application";
            }
        }
        return "app.wsgi:application";
    }

    private String toPythonModule(String appRelativePyPath) {
        String noExt = appRelativePyPath.endsWith(".py")
                ? appRelativePyPath.substring(0, appRelativePyPath.length() - 3)
                : appRelativePyPath;
        return noExt.replace('/', '.');
    }
}
