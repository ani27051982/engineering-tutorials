"""Blue/green deployment pattern: deploy to the idle side, health-check, switch atomically, roll back instantly.

Author: Animesh Kumar Dubey
"""

from microservices.bluegreen.blue_green import BLUE, GREEN, BlueGreenDeployment, DeploymentError

__all__ = ["BLUE", "GREEN", "BlueGreenDeployment", "DeploymentError"]
