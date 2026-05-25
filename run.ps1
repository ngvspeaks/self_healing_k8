$mvnDir = "apache-maven-3.9.6"
$mvnZip = "maven.zip"

if (Test-Path $mvnDir) { Write-Host "Local Maven exists" }
if (!(Test-Path $mvnDir)) {
    Write-Host "Downloading Maven..."
    Invoke-WebRequest -Uri "https://archive.apache.org/dist/maven/maven-3/3.9.6/binaries/apache-maven-3.9.6-bin.zip" -OutFile $mvnZip
    Write-Host "Extracting..."
    Expand-Archive -Path $mvnZip -DestinationPath .
    Remove-Item $mvnZip -Force
}

& ".\apache-maven-3.9.6\bin\mvn.cmd" spring-boot:run
